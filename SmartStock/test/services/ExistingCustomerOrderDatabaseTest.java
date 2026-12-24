package services;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.lang.reflect.*;
import java.sql.*;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/** Explicitly opted-in disposable database; never reads store connection settings. */
@EnabledIfSystemProperty(named="smartstock.test.orderDatabaseUrl", matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/customer_order_test")
class ExistingCustomerOrderDatabaseTest {
    private static final Gson JSON=LanJson.create();
    private static final String DEVICE="00000000-0000-0000-0000-000000000991";

    @Test void createsOrdersForAnExistingAccount()throws Exception {
        try(var c=DriverManager.getConnection(System.getProperty("smartstock.test.orderDatabaseUrl"),"postgres","")) {
            try(var s=c.createStatement()){s.execute("DROP SCHEMA IF EXISTS storefront CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public");}
            SchemaContractService.installLocalBaseline(c);
            c.setAutoCommit(false);
            try(var s=c.createStatement()) {
                s.execute("INSERT INTO locations(location_id,name) VALUES(991,'Order test store')");
                s.execute("INSERT INTO users(user_id,username,full_name,role_id,is_active) VALUES(991,'order-test','Order Tester',1,true)");
                s.execute("INSERT INTO devices(device_id,installation_id,device_name,last_store_id,allow_orders,is_blocked) VALUES('"+DEVICE+"','order-test','Order test register',991,true,false)");
                s.execute("INSERT INTO company_customization(location_id) VALUES(991)");
                s.execute("INSERT INTO customer_accounts(customer_id,name,phone,account_number) VALUES(991,'Existing Customer','7058194','CA-991')");
                ServerRequestIdentity.bind(991,991,"Order test store","Order Tester",DEVICE,"Order test register");
                s.execute("INSERT INTO products(product_id,name,sku,price,is_active) VALUES(991,'Diary','ORDER-DIARY',1000,true)");
                s.execute("INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES(991,991,12)");
                s.execute("INSERT INTO products(product_id,name,sku,price,is_active) VALUES(990,'Cap','ORDER-CAP',250,true)");
                s.execute("INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES(990,991,3)");
                var stockOrder = JSON.fromJson("""
                        {customerName:'Stock test customer',customerPhone:'',amountPaid:400,paymentMethod:'CARD',paymentReference:'test-deposit',lines:[]}
                        """, com.google.gson.JsonObject.class);
                var diary = JSON.fromJson("""
                        {inventoryProductId:991,itemName:'Diary',customizationDetails:'Inventory item | SKU: ORDER-DIARY',
                         pricingType:'FIXED',unitPrice:1000,baseItemPrice:1000,
                         originalLineTotal:1000,minimumDepositPercent:0,printCharge:0,printLineCount:0,printAddons:[]}
                        """, com.google.gson.JsonObject.class);
                var cap = JSON.fromJson("""
                        {inventoryProductId:990,itemName:'Cap',customizationDetails:'Inventory item | SKU: ORDER-CAP',
                         pricingType:'FIXED',unitPrice:250,baseItemPrice:250,
                         originalLineTotal:250,minimumDepositPercent:0,printCharge:0,printLineCount:0,printAddons:[]}
                        """, com.google.gson.JsonObject.class);
                stockOrder.getAsJsonArray("lines").add(cap);
                for (int i = 0; i < 12; i++) stockOrder.getAsJsonArray("lines").add(diary);
                var stockRequest = JSON.fromJson(stockOrder, ServerCustomOrderDataService.OrderSaveRequest.class);
                s.execute("UPDATE inventory SET quantity_on_hand=8 WHERE product_id=991 AND location_id=991");
                var shortage = assertThrows(CustomOrderInventoryService.InsufficientStock.class,
                        () -> ServerCustomOrderDataService.saveCustomOrder(c, trusted(c, stockRequest, true), true));
                assertEquals("Insufficient stock for Diary. This order needs 12 and this store has 8 on hand. "
                        + "Update the order quantity or receive stock before saving.", shortage.getMessage());
                try (var rows = s.executeQuery("""
                        SELECT quantity_on_hand, (SELECT count(*) FROM custom_orders),
                            (SELECT count(*) FROM custom_order_payments),
                            (SELECT quantity_on_hand FROM inventory WHERE product_id=990 AND location_id=991)
                        FROM inventory WHERE product_id=991 AND location_id=991
                        """)) {
                    assertTrue(rows.next());
                    assertEquals(8, rows.getInt(1));
                    assertEquals(0, rows.getInt(2));
                    assertEquals(0, rows.getInt(3));
                    assertEquals(3, rows.getInt(4));
                }
                var stockCorrection = c.setSavepoint();
                var stockLines = stockOrder.getAsJsonArray("lines");
                while (stockLines.size() > 3) stockLines.remove(stockLines.size() - 1);
                s.execute("""
                        INSERT INTO products(product_id,name,sku,price,is_active,product_type) VALUES
                        (992,'Setup','ORDER-SETUP',250,true,'SERVICE'),
                        (993,'Extras','ORDER-EXTRAS',250,true,'NON_INVENTORY')
                        """);
                for (int id : new int[]{992,993}) {
                    var extra = cap.deepCopy();
                    extra.addProperty("inventoryProductId",id);
                    stockLines.add(extra);
                }
                stockOrder.addProperty("amountPaid", 2750);
                var corrected = JSON.fromJson(stockOrder, ServerCustomOrderDataService.OrderSaveRequest.class);
                ServerCustomOrderDataService.saveCustomOrder(c, trusted(c, corrected, true), true);
                try (var rows = s.executeQuery("""
                        SELECT product_id, quantity_on_hand FROM inventory
                        WHERE product_id IN (990,991) AND location_id=991 ORDER BY product_id
                        """)) {
                    assertTrue(rows.next());
                    assertEquals(990, rows.getInt(1));
                    assertEquals(2, rows.getInt(2));
                    assertTrue(rows.next());
                    assertEquals(991, rows.getInt(1));
                    assertEquals(6, rows.getInt(2));
                }
                try (var rows = s.executeQuery("""
                        SELECT custom_order_id, custom_order_line_id, item_name FROM custom_order_lines
                        WHERE inventory_product_id IN (992,993) ORDER BY inventory_product_id
                        """)) {
                    for (String name : java.util.List.of("Setup","Extras")) {
                        assertTrue(rows.next());
                        assertEquals(name,rows.getString(3));
                        assertTrue(CustomOrderInventoryService.restock(c,rows.getLong(1),rows.getLong(2),
                                991,991,"Order Tester",DEVICE,"Order test register","Refund"));
                    }
                }
                try (var rows = s.executeQuery("""
                        SELECT (SELECT count(*) FROM inventory WHERE product_id IN (992,993)),
                               (SELECT count(*) FROM inventory_movements WHERE product_id IN (992,993))
                        """)) {
                    assertTrue(rows.next());
                    assertEquals(0,rows.getInt(1));
                    assertEquals(0,rows.getInt(2));
                }
                c.rollback(stockCorrection);
                var submitted=JSON.fromJson("""
                    {selectedCustomer:{customerId:991},customerName:'Existing Customer',customerPhone:'7058194',
                     amountPaid:0,applyCustomerDiscount:true,
                     lines:[{itemName:'Test order',customizationDetails:'Test customization',pricingType:'FIXED',unitPrice:1000,baseItemPrice:1000,
                       originalLineTotal:1000,minimumDepositPercent:0,printCharge:0,printLineCount:0,printAddons:[]}]}
                    """,ServerCustomOrderDataService.OrderSaveRequest.class);
                // Typing an owned number without selecting its account is rejected.
                var unselected=JSON.toJsonTree(submitted).getAsJsonObject();unselected.remove("selectedCustomer");
                var point=c.setSavepoint();
                var duplicate=JSON.fromJson(unselected,ServerCustomOrderDataService.OrderSaveRequest.class);
                assertEquals("23505",assertThrows(SQLException.class,()->ServerCustomOrderDataService.saveCustomOrder(c,trusted(c,duplicate))).getSQLState());
                c.rollback(point);
                // Selecting the account after that rejection must save the entire bulk order.
                var bulk = JSON.toJsonTree(submitted).getAsJsonObject();
                var units = bulk.getAsJsonArray("lines");
                var sticker = units.get(0).getAsJsonObject();
                sticker.addProperty("itemName", "Custom sticker");
                for (int i = 1; i < 501; i++) units.add(sticker);
                submitted = JSON.fromJson(bulk, ServerCustomOrderDataService.OrderSaveRequest.class);
                String number=ServerCustomOrderDataService.saveCustomOrder(c,trusted(c,submitted));
                try(var p=c.prepareStatement("""
                        SELECT customer_id, customer_phone, total_amount,
                            (SELECT count(*) FROM custom_order_lines l WHERE l.custom_order_id=o.custom_order_id)
                        FROM custom_orders o WHERE order_number=?
                        """)) {
                    p.setString(1,number);
                    try(var r=p.executeQuery()) {
                        assertTrue(r.next());
                        assertEquals(991,r.getInt(1));
                        assertEquals("+5927058194",r.getString(2));
                        assertEquals(501000,r.getInt(3));
                        assertEquals(501,r.getInt(4));
                    }
                }
                try(var r=s.executeQuery("SELECT count(*) FROM customer_accounts")){r.next();assertEquals(1,r.getInt(1));}

                unselected.addProperty("customerName","Walk-in customer");
                unselected.addProperty("customerPhone","");
                unselected.addProperty("amountPaid",400);
                unselected.addProperty("paymentMethod","CARD");
                unselected.addProperty("paymentReference","test-deposit");
                var oneTime=JSON.fromJson(unselected,ServerCustomOrderDataService.OrderSaveRequest.class);
                String oneTimeNumber=ServerCustomOrderDataService.saveCustomOrder(c,trusted(c,oneTime,true),true);
                try(var p=c.prepareStatement("""
                        SELECT customer_id, customer_name, customer_phone, balance_due,
                            (SELECT count(*) FROM custom_order_payments p WHERE p.custom_order_id=o.custom_order_id),
                            (SELECT count(*) FROM customer_account_transactions t WHERE t.custom_order_id=o.custom_order_id)
                        FROM custom_orders o WHERE order_number=?
                        """)) {
                    p.setString(1,oneTimeNumber);
                    try(var r=p.executeQuery()) {
                        assertTrue(r.next());
                        assertNull(r.getObject(1));
                        assertEquals("Walk-in customer",r.getString(2));
                        assertEquals("",r.getString(3));
                        assertEquals(600,r.getInt(4));
                        assertEquals(1,r.getInt(5));
                        assertEquals(0,r.getInt(6));
                    }
                }
                try(var r=s.executeQuery("SELECT count(*) FROM customer_accounts")){r.next();assertEquals(1,r.getInt(1));}
            }finally{ServerRequestIdentity.clear();c.rollback();}
        }
    }

    private static ServerCustomOrderDataService.OrderSaveRequest trusted(Connection c,ServerCustomOrderDataService.OrderSaveRequest request)throws Exception {
        return trusted(c,request,false);
    }

    private static ServerCustomOrderDataService.OrderSaveRequest trusted(Connection c,ServerCustomOrderDataService.OrderSaveRequest request,boolean oneTimeCustomer)throws Exception {
        Constructor<?> ctor=LanApiServer.class.getDeclaredConstructors()[0];ctor.setAccessible(true);
        Object server=ctor.newInstance(new Object[ctor.getParameterCount()]);
        Method method=Arrays.stream(LanApiServer.class.getDeclaredMethods()).filter(m->m.getName().equals("trustedCustomOrderRequest")).findFirst().orElseThrow();method.setAccessible(true);
        Class<?>[] types=method.getParameterTypes();
        Object device=JSON.fromJson("{deviceId:'"+DEVICE+"'}",types[1]);
        Object session=JSON.fromJson("{userId:991,locationId:991}",types[2]);
        Object user=JSON.fromJson("{userId:991,username:'order-test',fullName:'Order Tester',role:'ADMIN',locationId:991,locationName:'Order test store'}",types[3]);
        try{return (ServerCustomOrderDataService.OrderSaveRequest)method.invoke(server,c,device,session,user,request,oneTimeCustomer,null);}
        catch(InvocationTargetException e){if(e.getCause() instanceof Exception cause)throw cause;throw e;}
    }
}
