package services;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "smartstock.test.webOrderDatabaseUrl",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/web_order_test")
class CustomOrderWebIntakeDatabaseTest {
    @Test void savesUnpaidAndInternalExpenseOrders() throws Exception {
        try (var connection = DriverManager.getConnection(System.getProperty("smartstock.test.webOrderDatabaseUrl"), "postgres", "")) {
            SchemaContractService.installLocalBaseline(connection);
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("INSERT INTO locations(location_id,name) VALUES(991,'Order test store')");
                statement.execute("INSERT INTO users(user_id,username,full_name,role_id,is_active) VALUES(991,'web-order-test','Order Tester',1,true)");
                statement.execute("INSERT INTO company_customization(location_id) VALUES(991)");
                statement.execute("INSERT INTO customer_accounts(customer_id,name,phone,account_number) VALUES(991,'Test Customer','5550123','CA-991')");
                statement.execute("""
                        INSERT INTO custom_order_items(custom_item_id,item_name,product_type,pricing_type,fixed_price)
                        VALUES(991,'Catalog shirt','NON_INVENTORY','FIXED',2500)
                        """);
                var body = LanJson.create().fromJson("""
                        {"draft":{"units":[{"source":"CATALOG","itemId":991,"itemNotes":"Print on front"}],
                         "customer":{"id":991},"dueDate":"2026-12-15","expectedTotal":2500}}
                        """, JsonObject.class);
                var create = CustomOrderWebIntake.class.getDeclaredMethod("create", Connection.class, int.class,
                        int.class, String.class, Set.class, UUID.class, String.class, JsonObject.class);
                create.setAccessible(true);
                create.invoke(null, connection, 991, 991, "Order Tester", Set.of("CREATE_CUSTOM_ORDER"),
                        UUID.randomUUID(), UUID.randomUUID().toString(), body);
                try (var rows = statement.executeQuery("""
                        SELECT o.payment_status,o.amount_paid,o.balance_due,l.customization_details,l.order_instructions
                        FROM custom_orders o JOIN custom_order_lines l USING(custom_order_id)
                        WHERE o.location_id=991 AND l.custom_item_id=991
                        """)) {
                    assertTrue(rows.next());
                    assertEquals("UNPAID", rows.getString(1));
                    assertEquals(0, rows.getBigDecimal(2).signum());
                    assertEquals(2500, rows.getBigDecimal(3).intValueExact());
                    assertEquals("", rows.getString(4));
                    assertEquals("Print on front", rows.getString(5));
                    assertFalse(rows.next());
                }
                statement.execute("""
                        INSERT INTO products(product_id,name,sku,price,is_active,product_type) VALUES
                        (992,'Setup','ORDER-SETUP',250,true,'SERVICE'),
                        (993,'Extras','ORDER-EXTRAS',250,true,'NON_INVENTORY')
                        """);
                var extras = LanJson.create().fromJson("""
                        {"draft":{"units":[{"source":"INVENTORY","itemId":992},{"source":"INVENTORY","itemId":993}],
                         "customer":{"id":991},"dueDate":"2026-12-15","expectedTotal":500}}
                        """, JsonObject.class);
                create.invoke(null, connection, 991, 991, "Order Tester", Set.of("CREATE_CUSTOM_ORDER"),
                        UUID.randomUUID(), UUID.randomUUID().toString(), extras);
                try (var rows = statement.executeQuery("SELECT count(*) FROM custom_order_lines WHERE inventory_product_id IN (992,993)")) {
                    assertTrue(rows.next());
                    assertEquals(2,rows.getInt(1));
                }
                var draft = body.getAsJsonObject("draft");
                draft.remove("customer");
                var authorization = new JsonObject();
                authorization.addProperty("representativeName", "Order Tester");
                draft.add("storeExpense", authorization);
                var expensePermissions = Set.of("CREATE_CUSTOM_ORDER", "RECORD_STOCK_EXPENSE");
                var browser = UUID.randomUUID();
                String key = UUID.randomUUID().toString();
                var forbidden = assertThrows(InvocationTargetException.class, () ->
                        create.invoke(null,connection,991,991,"Order Tester",Set.of("CREATE_CUSTOM_ORDER"),browser,key,body));
                assertInstanceOf(MobileDeviceService.Denied.class, forbidden.getCause());
                var signatureAttempt = connection.setSavepoint();
                var unsigned = assertThrows(InvocationTargetException.class, () ->
                        create.invoke(null,connection,991,991,"Order Tester",expensePermissions,browser,key,body));
                assertInstanceOf(IllegalArgumentException.class, unsigned.getCause());
                connection.rollback(signatureAttempt);

                var signature = new BufferedImage(200, 60, BufferedImage.TYPE_INT_ARGB);
                var pen = signature.createGraphics();
                pen.setColor(java.awt.Color.BLACK);
                pen.drawLine(10, 10, 150, 45);
                pen.dispose();
                var png = new ByteArrayOutputStream();
                ImageIO.write(signature,"png",png);
                authorization.addProperty("signaturePngBase64",Base64.getEncoder().encodeToString(png.toByteArray()));
                create.invoke(null,connection,991,991,"Order Tester",expensePermissions,browser,key,body);
                create.invoke(null,connection,991,991,"Order Tester",expensePermissions,browser,key,body);
                try (var rows = statement.executeQuery("""
                        SELECT o.customer_id,o.payment_status,o.amount_paid,o.balance_due,e.amount,
                               e.payee,e.representative_name,e.signature_png,o.customer_name
                        FROM custom_orders o JOIN expenses e ON e.source_type='CUSTOM_ORDER_STORE_EXPENSE'
                            AND e.source_id=o.custom_order_id::text AND e.location_id=o.location_id
                        WHERE o.location_id=991 AND o.payment_method='STORE_EXPENSE'
                        """)) {
                    assertTrue(rows.next());
                    assertNull(rows.getObject(1));
                    assertEquals("PAID",rows.getString(2));
                    assertEquals(0,rows.getBigDecimal(3).signum());
                    assertEquals(0,rows.getBigDecimal(4).signum());
                    assertEquals(2500,rows.getBigDecimal(5).intValueExact());
                    assertEquals(StockLedgerService.expenseAccountName(connection,991),rows.getString(6));
                    assertEquals("Order Tester",rows.getString(7));
                    assertArrayEquals(png.toByteArray(),rows.getBytes(8));
                    assertEquals("Deckers Order test store",rows.getString(9));
                    assertFalse(rows.next());
                }
            } finally {
                connection.rollback();
            }
        }
    }
}
