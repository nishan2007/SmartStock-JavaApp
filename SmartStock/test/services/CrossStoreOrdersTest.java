package services;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CrossStoreOrdersTest {
    @Test void peerSignatureBindsStoreTimePathAndBody() {
        String secret = UUID.randomUUID().toString() + UUID.randomUUID();
        long now = 1_800_000_000L;
        String time = Long.toString(now);
        String body = "{\"target\":2,\"action\":\"LIST\",\"payload\":{}}";
        String signature = LanSecurity.hmacSha256(secret, CrossStoreOrderPeer.PATH + "\n1\n" + time + "\n" + body);
        assertTrue(CrossStoreOrderPeer.verify(secret, 1, time, signature, body, now));
        assertFalse(CrossStoreOrderPeer.verify(secret, 3, time, signature, body, now));
        assertFalse(CrossStoreOrderPeer.verify(secret, 1, time, signature, body + " ", now));
        assertFalse(CrossStoreOrderPeer.verify(secret, 1, time, signature, body, now + 121));
        assertFalse(CrossStoreOrderPeer.verify(null, 1, time, signature, body, now));
    }

    @Test void twoStoreVisibilityAndIdempotentDelivery() throws Exception {
        String admin = System.getProperty("pricing.test.admin", "");
        assumeTrue(!admin.isBlank());
        assertEquals("jdbc:postgresql://127.0.0.1:55443/postgres", admin);
        String database = "cross_orders_" + UUID.randomUUID().toString().replace("-", "");
        String employee = UUID.randomUUID().toString();
        String device = UUID.randomUUID().toString();
        try (Connection root = DriverManager.getConnection(admin, "pricing_test", "")) {
            sql(root, "CREATE DATABASE " + database);
            try (Connection c = DriverManager.getConnection(admin.replace("/postgres", "/" + database), "pricing_test", "")) {
                SchemaContractService.installLocalBaseline(c);
                assertTrue(SchemaContractService.validateLocal(c).ready());
                sql(c, """
                        INSERT INTO locations(location_id,name)
                        VALUES(991,'Rosehall'),(992,'Assigned store'),(993,'Unrelated store');
                        INSERT INTO custom_orders(custom_order_id,order_number,customer_name,customer_phone,location_id,balance_due)
                        VALUES(991,'CO-991','Test customer','',991,50);
                        INSERT INTO custom_order_lines(custom_order_line_id,custom_order_id,item_name,pricing_type,unit_price,line_total,customization_details)
                        VALUES(9911,991,'Custom banner','FIXED',50,50,'');
                        """);
                sql(c, "INSERT INTO users(user_id,username,full_name,role_id,auth_user_id) VALUES (991,'order-test','Test employee',1,'" + employee + "')");
                c.setAutoCommit(false);
                CrossStoreOrders.saveAssignment(c,991,991,992,991,"Test employee",device,"Test register");
                CrossStoreOrders.saveAssignment(c,991,991,992,991,"Test employee",device,"Test register");
                assertThrows(EmployeeWebServer.WebError.class,
                        () -> CrossStoreOrders.saveAssignment(c,991,991,993,991,"Test employee",device,"Test register"));
                assertEquals(1,CrossStoreOrders.rows(c,991,null).size());
                assertEquals(1,CrossStoreOrders.serve(c,991,992,"LIST",new JsonObject()).getAsJsonArray("orders").size());
                assertTrue(CrossStoreOrders.serve(c,991,993,"LIST",new JsonObject()).getAsJsonArray("orders").isEmpty());
                JsonObject payload = new JsonObject();
                payload.addProperty("orderId",991);
                assertThrows(SecurityException.class, () -> CrossStoreOrders.serve(c,991,993,"READ",payload));
                assertEquals("CO-991",CrossStoreOrders.serve(c,991,992,"READ",payload).get("orderNumber").getAsString());
                JsonArray lines = new JsonArray();
                lines.add(9911);
                payload.add("lineIds",lines);
                payload.addProperty("actor",employee);
                payload.addProperty("device",device);
                payload.addProperty("status","STARTED");
                var expected=new JsonObject();
                expected.addProperty("9911","NOT_STARTED");
                payload.add("expectedStages",expected);
                CrossStoreOrders.serve(c,991,992,"PRODUCTION",payload);
                var snapshot=CrossStoreOrders.serve(c,991,992,"READ",payload);
                assertEquals("STARTED",snapshot.getAsJsonObject("orderDetails").getAsJsonArray("lines")
                        .get(0).getAsJsonObject().get("production_status").getAsString());
                assertThrows(EmployeeWebServer.WebError.class,() -> CrossStoreOrders.serve(c,991,992,"DELIVER",payload));
                JsonObject tender=payload.deepCopy();
                UUID paymentId=UUID.randomUUID();
                tender.addProperty("operationId",paymentId.toString());
                tender.addProperty("action","PAYMENT");tender.addProperty("method","CASH");
                tender.addProperty("amount",50);tender.addProperty("cashAllowed",true);
                installRegister(c,device);
                assertEquals("QUEUED",CrossStoreOrderTill.queue(c,992,991,991,"Test employee",
                        UUID.fromString(device),paymentId,tender).get("state").getAsString());
                assertThrows(java.sql.SQLException.class,()->CrossStoreOrderTill.requireDrawerSettled(c,992));
                var payment=CrossStoreOrders.serve(c,991,992,"TILL",tender);
                assertEquals(50,payment.get("amount").getAsInt());
                assertEquals(payment,CrossStoreOrders.serve(c,991,992,"TILL",tender));
                assertEquals(1,scalar(c,"SELECT count(*) FROM custom_order_payments WHERE custom_order_id=991 AND payment_store_id=992"));
                var beforeDelivery=c.setSavepoint();
                assertThrows(EmployeeWebServer.WebError.class,()->CrossStoreOrders.serve(c,991,992,"DELIVER",payload));
                c.rollback(beforeDelivery);
                CrossStoreOrderTill.update(c,paymentId,payment,"POSTED");
                assertEquals(50,CashDrawerService.calculateExpectedCash(c,992).intValueExact());
                CrossStoreOrders.serve(c,991,992,"TILL_ACK",tender);
                CrossStoreOrderTill.update(c,paymentId,payment,"COMPLETE");
                CrossStoreOrders.serve(c,991,992,"DELIVER",payload);
                CrossStoreOrders.serve(c,991,992,"DELIVER",payload);
                try (var p=c.prepareStatement("SELECT delivery_store_id FROM custom_order_line_deliveries WHERE custom_order_id=991");
                     var r=p.executeQuery()) {
                    assertTrue(r.next());
                    assertEquals(992,r.getInt(1));
                    assertFalse(r.next());
                }
                assertEquals("DELIVERED",CrossStoreOrders.rows(c,991,null).get(0).status());
                UUID refundId=UUID.randomUUID();
                tender.addProperty("operationId",refundId.toString());
                tender.addProperty("action","REVERSE_PAYMENT");
                tender.addProperty("reason","Test refund");
                tender.addProperty("paymentId",scalar(c,"SELECT custom_order_payment_id FROM custom_order_payments WHERE custom_order_id=991"));
                CrossStoreOrderTill.queue(c,992,991,991,"Test employee",UUID.fromString(device),refundId,tender);
                var refund=CrossStoreOrders.serve(c,991,992,"TILL",tender);
                assertEquals("REFUND",refund.get("paymentAction").getAsString());
                CrossStoreOrderTill.update(c,refundId,refund,"POSTED");
                assertEquals(0,CashDrawerService.calculateExpectedCash(c,992).intValueExact());
                assertEquals(50,CashDrawerService.calculateReturnedCash(c,992).intValueExact());
                CrossStoreOrders.serve(c,991,992,"TILL_ACK",tender);
                assertEquals(50,scalar(c,"SELECT balance_due FROM custom_orders WHERE custom_order_id=991"));
                verifyStock(c,device);
                c.rollback();
            } finally {
                sql(root, "DROP DATABASE " + database);
            }
        }
    }

    private static void installRegister(Connection c,String device)throws Exception {
        sql(c,"INSERT INTO devices(device_id,installation_id,device_name) VALUES('"+device+"','cross-test','Cross-store register')");
        sql(c,"INSERT INTO cash_drawers(cash_drawer_id,location_id,drawer_name) VALUES(992,992,'Cross-store drawer')");
        sql(c,"INSERT INTO cash_drawer_device_assignments(cash_drawer_id,location_id,device_id) VALUES(992,992,'"+device+"')");
        sql(c,"INSERT INTO cash_drawer_sessions(cash_drawer_session_id,cash_drawer_id,location_id,device_id,drawer_name) VALUES(992,992,992,'"+device+"','Cross-store drawer')");
    }

    private static void verifyStock(Connection c,String device)throws Exception {
        sql(c,"""
                INSERT INTO products(product_id,name,sku,price,is_active) VALUES(991,'Stock shirt','STOCK-991',50,true);
                INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES(991,991,3),(991,992,0);
                INSERT INTO custom_orders(custom_order_id,order_number,customer_name,customer_phone,location_id)
                VALUES(994,'CO-994','Test customer','',991);
                INSERT INTO custom_order_lines(custom_order_line_id,custom_order_id,item_name,pricing_type,
                    unit_price,line_total,customization_details,inventory_product_id)
                VALUES(9941,994,'Stock shirt','FIXED',50,50,'',991);
                """);
        JsonObject selection=new JsonObject();selection.addProperty("9941",992);
        assertEquals("QUEUED",CrossStoreOrderStock.prepareAssignment(c,991,994,992,991,"Test employee",device,
                "Test register",selection).get("state").getAsString());
        finishStock(c,994,"REJECTED");
        assertEquals(3,scalar(c,"SELECT quantity_on_hand FROM inventory WHERE product_id=991 AND location_id=991"));
        sql(c,"UPDATE inventory SET quantity_on_hand=2 WHERE product_id=991 AND location_id=992");
        CrossStoreOrderStock.prepareAssignment(c,991,994,992,991,"Test employee",device,"Test register",selection);
        finishStock(c,994,"COMPLETE");
        assertEquals(4,scalar(c,"SELECT quantity_on_hand FROM inventory WHERE product_id=991 AND location_id=991"));
        assertEquals(1,scalar(c,"SELECT quantity_on_hand FROM inventory WHERE product_id=991 AND location_id=992"));
        assertEquals(992,scalar(c,"SELECT stock_source_store_id FROM custom_order_lines WHERE custom_order_line_id=9941"));
        assertTrue(CustomOrderInventoryService.restock(c,994,9941,991,991,"Test employee",device,"Test register","Restock"));
        assertTrue(CustomOrderInventoryService.restock(c,994,9941,991,991,"Test employee",device,"Test register","Restock"));
        finishStock(c,994,"COMPLETE");
        assertEquals(2,scalar(c,"SELECT quantity_on_hand FROM inventory WHERE product_id=991 AND location_id=992"));
    }

    private static void finishStock(Connection c,long order,String expected) throws Exception {
        try(var p=c.prepareStatement("""
                SELECT operation_id,action,payload::text FROM cross_store_order_stock_jobs
                WHERE order_id=? AND state='QUEUED'
                """)){
            p.setLong(1,order);
            try(var r=p.executeQuery()){
                assertTrue(r.next());
                var payload=com.google.gson.JsonParser.parseString(r.getString(3)).getAsJsonObject();
                var job=new CrossStoreOrderStock.Job(r.getObject(1,UUID.class),order,991,992,r.getString(2),payload);
                assertFalse(r.next());
                var result=CrossStoreOrders.serve(c,992,991,"STOCK",payload);
                assertEquals(expected,result.get("state").getAsString());
                assertEquals(result,CrossStoreOrders.serve(c,992,991,"STOCK",payload));
                CrossStoreOrderStock.finish(c,job,result);
            }
        }
    }

    private static int scalar(Connection c,String sql)throws Exception {
        try(var p=c.prepareStatement(sql);var r=p.executeQuery()){assertTrue(r.next());return r.getInt(1);}
    }

    private static void sql(Connection c, String sql) throws Exception {
        try (var statement = c.createStatement()) {
            statement.execute(sql);
        }
    }
}
