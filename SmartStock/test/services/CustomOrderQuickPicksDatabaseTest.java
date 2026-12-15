package services;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CustomOrderQuickPicksDatabaseTest {
    private static final String ADMIN = "jdbc:postgresql://127.0.0.1:55444/postgres";
    private static final String USER = "quick_pick_test";
    private static final String DEVICE = "cbc7e855-087d-4df7-abe1-e3b914211466";

    @Test void savesOneLineWithStockAndSnapshotsAndRejectsStaleOrCompetingOrders() throws Exception {
        String admin = System.getProperty("quick.picks.test.admin","");
        assumeTrue(!admin.isBlank());
        assertEquals(ADMIN,admin);
        String db = "quick_pick_" + UUID.randomUUID().toString().replace("-","");
        String url = admin.replace("/postgres","/"+db);
        try (Connection root = DriverManager.getConnection(admin,USER,"")) {
            sql(root,"CREATE DATABASE " + db);
            try (Connection c = DriverManager.getConnection(url,USER,"")) {
                SchemaContractService.installLocalBaseline(c);
                assertTrue(SchemaContractService.validateLocal(c).ready());
                sql(c,"ALTER TABLE custom_order_lines DROP COLUMN quick_pick_snapshot; DROP TABLE custom_order_quick_picks");
                SchemaContractService.ensureCustomOrderQuickPicksUpgrade(c);
                assertTrue(SchemaContractService.validateLocal(c).ready());
                sql(c,"""
                        INSERT INTO locations(location_id,name) VALUES(991,'Quick Pick test');
                        INSERT INTO users(user_id,username,full_name,role_id) VALUES(991,'quick-pick-user','Test Operator',1);
                        INSERT INTO devices(device_id,installation_id,device_name,last_store_id,allow_orders,is_blocked)
                            VALUES('cbc7e855-087d-4df7-abe1-e3b914211466','quick-pick-test','Test POS',991,true,false);
                        INSERT INTO company_customization(location_id,custom_order_minimum_deposit_percent) VALUES(991,0);
                        INSERT INTO products(product_id,name,sku,price,is_active)
                            VALUES(991,'Stand','QP-STAND',300,true),(992,'Foam board','QP-BOARD',200,true);
                        INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES(991,991,3),(992,991,1);
                        INSERT INTO custom_order_print_materials(print_material_id,material_name) VALUES(991,'Board printing');
                        INSERT INTO custom_order_print_size_presets(print_size_preset_id,print_material_id,preset_name,fixed_price)
                            VALUES(991,991,'Wedding board print',100);
                        """);
                bind();
                c.setAutoCommit(false);
                var definition = new CustomOrderQuickPicks.Definition(null,"Wedding Board",true,
                        List.of(new CustomOrderQuickPicks.Component(991,1),new CustomOrderQuickPicks.Component(992,1)),List.of(991L));
                long id = CustomOrderQuickPicks.save(c,definition);
                c.commit();
                var quote = activeQuote(c,id).withQuantity(2);
                assertMoney(600,quote.total());

                var failure = assertThrows(SQLException.class,() -> save(c,quote,false));
                assertTrue(failure.getMessage().contains("Foam board"));
                c.rollback();
                assertEquals(3,stock(c,991));
                assertEquals(1,stock(c,992));
                assertEquals(0,scalar(c,"SELECT count(*) FROM custom_orders"));
                sql(c,"UPDATE inventory SET quantity_on_hand=3 WHERE product_id=992");
                c.commit();

                UUID device = UUID.fromString(DEVICE);
                String key = UUID.randomUUID().toString();
                String operation = "custom-orders.create.v1";
                String hash = LanSecurity.sha256(LanJson.create().toJson(quote));
                assertNull(LanApiServer.loadIdempotentResult(c,device,key,operation,hash));
                String number = Boolean.getBoolean("quick.picks.swing.test")
                        ? save(c,quote,true,swingCartLine(quote))
                        : save(c,quote,true);
                LanApiServer.completeIdempotency(c,device,key,java.util.Map.of("orderNumber",number));
                c.commit();
                assertEquals(1,stock(c,991));
                assertEquals(1,stock(c,992));
                long order = scalar(c,"SELECT custom_order_id FROM custom_orders WHERE order_number='"+number+"'");
                assertEquals(1,scalar(c,"SELECT count(*) FROM custom_order_lines WHERE custom_order_id="+order));
                assertEquals(2,scalar(c,"SELECT count(*) FROM inventory_movements WHERE reason='CUSTOM_ORDER' AND change_qty=-2"));
                assertEquals(number,LanApiServer.loadIdempotentResult(c,device,key,operation,hash).get("orderNumber"));
                c.commit();
                assertEquals(200,scalar(c,"SELECT print_charge FROM custom_order_line_print_addons"));
                assertEquals(2,scalar(c,"SELECT print_line_count FROM custom_order_line_print_addons"));

                sql(c,"""
                        UPDATE products SET price=350 WHERE product_id=991;
                        UPDATE custom_order_print_size_presets SET fixed_price=140,preset_name='Updated print' WHERE print_size_preset_id=991;
                        """);
                c.commit();
                String holdId = UUID.randomUUID().toString();
                var hold = new com.google.gson.JsonObject();
                hold.addProperty("action","CREATE");
                hold.addProperty("id",holdId);
                hold.addProperty("name","Wedding Board");
                hold.add("draft",LanJson.create().toJsonTree(java.util.Map.of("attachments",List.of(),
                        "lines",List.of(java.util.Map.of("files",List.of(),"request",java.util.Map.of("quickPick",quote))))));
                CustomOrderHeldCartService.execute(c,hold,991,991,DEVICE);
                hold.addProperty("action","FINISH");
                CustomOrderHeldCartService.execute(c,hold,991,991,DEVICE);
                hold.addProperty("action","RESUME");
                var resumed = (com.google.gson.JsonObject)CustomOrderHeldCartService.execute(c,hold,991,991,DEVICE).get("draft");
                var savedQuote = LanJson.create().fromJson(resumed.getAsJsonArray("lines").get(0).getAsJsonObject()
                        .getAsJsonObject("request").get("quickPick"),CustomOrderQuickPicks.Quote.class);
                assertEquals(quote.version(),savedQuote.version());
                assertThrows(CustomOrderQuickPicks.Unavailable.class,() -> save(c,savedQuote,false));
                c.rollback();
                CustomOrderQuickPicks.save(c,new CustomOrderQuickPicks.Definition(id,definition.name(),true,
                        List.of(new CustomOrderQuickPicks.Component(991,2)),List.of(991L)));
                c.commit();

                var details = CustomOrderPricingService.details(c,order,991);
                var saved = details.lines().get(0);
                assertTrue(saved.quickPick());
                assertMoney(1000,saved.configuredRate());
                assertEquals("Wedding board print",saved.addons().get(0).printSizeName());
                var pricing = new CustomOrderPricingService.PricingLine(saved.lineId(),null,null,saved.configuredRate(),
                        saved.addons(),BigDecimal.ZERO,null,null,null,null);
                var calculated = CustomOrderPricingService.calculate(saved,pricing,BigDecimal.ZERO,false);
                assertMoney(1200,calculated.total());
                CustomOrderPricingService.finalizePrice(c,order,991,details,
                        List.of(new CustomOrderPricingService.AuthorizedLine(saved,pricing,calculated,null,null,null,null)),
                        null,991,"Test Operator",DEVICE,"Test POS");
                c.commit();

                var partial = new LanCustomOrderWorkflowService.ReturnRequest(saved.lineId(),BigDecimal.TEN,true,"RESTOCK");
                assertThrows(SQLException.class,() -> LanCustomOrderWorkflowService.lineReturn(c,order,List.of(partial),
                        "CARD","test","Partial refund",991,991,"Test Operator",DEVICE,"Test POS"));
                c.rollback();
                assertEquals(1,stock(c,991));
                assertEquals(1,stock(c,992));
                var full = new LanCustomOrderWorkflowService.ReturnRequest(saved.lineId(),BigDecimal.valueOf(1200),false,"RESTOCK");
                LanCustomOrderWorkflowService.returnAndCancel(c,order,List.of(full),"CARD","test","Cancellation",
                        991,991,"Test Operator",DEVICE,"Test POS");
                LanCustomOrderWorkflowService.returnAndCancel(c,order,List.of(full),"CARD","test","Cancellation",
                        991,991,"Test Operator",DEVICE,"Test POS");
                c.commit();
                assertEquals(3,stock(c,991));
                assertEquals(3,stock(c,992));

                var current = activeQuote(c,id);
                String first = save(c,current,false);
                var executor = Executors.newSingleThreadExecutor();
                var started = new java.util.concurrent.CountDownLatch(1);
                try {
                    var competing = executor.submit(() -> {
                        bind();
                        try (Connection other = DriverManager.getConnection(url,USER,"")) {
                            other.setAutoCommit(false);
                            started.countDown();
                            try {
                                save(other,current,false);
                                fail("Competing checkout should run out of stands");
                            } catch (SQLException expected) {
                                assertTrue(expected.getMessage().contains("Stand"));
                                other.rollback();
                            }
                        } finally {
                            ServerRequestIdentity.clear();
                        }
                        return null;
                    });
                    assertTrue(started.await(10,TimeUnit.SECONDS));
                    c.commit();
                    competing.get(20,TimeUnit.SECONDS);
                } finally {
                    executor.shutdownNow();
                }
                assertEquals(1,stock(c,991));
                assertEquals(3,stock(c,992));
                assertEquals(1,scalar(c,"SELECT count(*) FROM custom_orders WHERE order_number='"+first+"'"));
                CustomOrderQuickPicks.deactivate(c,id);
                assertTrue(CustomOrderQuickPicks.options(c).isEmpty());
                c.commit();
            } finally {
                ServerRequestIdentity.clear();
                sql(root,"DROP DATABASE " + db);
            }
        }
    }

    private static void bind() {
        ServerRequestIdentity.bind(991,991,"Quick Pick test","Test Operator",DEVICE,"Test POS");
    }

    private static CustomOrderQuickPicks.Quote activeQuote(Connection c,long id) throws SQLException {
        return CustomOrderQuickPicks.options(c).stream().filter(p -> p.id()==id).findFirst().orElseThrow().quote();
    }

    private static com.google.gson.JsonObject swingCartLine(CustomOrderQuickPicks.Quote quote) throws Exception {
        assertFalse(java.awt.GraphicsEnvironment.isHeadless());
        var request = new java.util.concurrent.atomic.AtomicReference<com.google.gson.JsonObject>();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var window = new ui.screens.customorders.CustomOrders();
            try {
                var type = window.getClass();
                var newTab = type.getDeclaredMethod("newOrderTab");
                newTab.setAccessible(true);
                var panel = newTab.invoke(window);
                var select = type.getDeclaredMethod("selectQuickPick",CustomOrderQuickPicks.Quote.class);
                select.setAccessible(true);
                select.invoke(window,quote);

                var price = panel.getClass().getDeclaredField("linePriceField");
                price.setAccessible(true);
                assertFalse(((javax.swing.JTextField)price.get(panel)).isEnabled());

                var notes = panel.getClass().getDeclaredField("lineNotesArea");
                notes.setAccessible(true);
                ((javax.swing.JTextArea)notes.get(panel)).setText("Welcome, Maya and Kai");
                var add = panel.getClass().getDeclaredField("addLineButton");
                add.setAccessible(true);
                ((javax.swing.JButton)add.get(panel)).doClick();

                var lines = type.getDeclaredField("lines");
                lines.setAccessible(true);
                var cart = (List<?>)lines.get(window);
                assertEquals(1,cart.size());
                var payload = cart.get(0).getClass().getDeclaredMethod("request");
                payload.setAccessible(true);
                request.set(LanJson.create().toJsonTree(payload.invoke(cart.get(0))).getAsJsonObject());
                assertEquals(2,request.get().getAsJsonObject("quickPick").get("quantity").getAsInt());
                assertEquals("Welcome, Maya and Kai",request.get().get("orderInstructions").getAsString());
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            } finally {
                window.dispose();
            }
        });
        return request.get();
    }

    private static String save(Connection c,CustomOrderQuickPicks.Quote quote,boolean pending) throws Exception {
        return save(c,quote,pending,null);
    }

    private static String save(Connection c,CustomOrderQuickPicks.Quote quote,boolean pending,com.google.gson.JsonObject fromSwing) throws Exception {
        var json = LanJson.create();
        var submitted = json.fromJson("""
                {pricingType:'FIXED',unitPrice:1,minimumDepositPercent:0,orderInstructions:'Welcome, Maya and Kai'}
                """,com.google.gson.JsonObject.class);
        submitted.add("quickPick",json.toJsonTree(quote));
        if (fromSwing!=null) submitted=fromSwing;
        var order = json.fromJson("{customerName:'Test Guest',customerPhone:'',amountPaid:0}",
                com.google.gson.JsonObject.class);
        order.add("lines",json.toJsonTree(List.of(submitted)));
        order.addProperty("pricingState",pending?"PENDING":"FINAL");

        var ctor = LanApiServer.class.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        var server = ctor.newInstance(new Object[ctor.getParameterCount()]);
        var method = java.util.Arrays.stream(LanApiServer.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("trustedCustomOrderRequest")).findFirst().orElseThrow();
        method.setAccessible(true);
        Class<?>[] types = method.getParameterTypes();
        var device = json.fromJson("{deviceId:'"+DEVICE+"'}",types[1]);
        var session = json.fromJson("{userId:991,locationId:991}",types[2]);
        var user = json.fromJson("{userId:991,username:'quick-pick-user',fullName:'Test Operator',role:'ADMIN',locationId:991,locationName:'Quick Pick test'}",types[3]);
        ServerCustomOrderDataService.OrderSaveRequest trusted;
        try {
            trusted = (ServerCustomOrderDataService.OrderSaveRequest)method.invoke(server,c,device,session,user,
                    json.fromJson(order,ServerCustomOrderDataService.OrderSaveRequest.class),true,null);
        } catch (java.lang.reflect.InvocationTargetException ex) {
            if (ex.getCause() instanceof Exception cause) throw cause;
            throw ex;
        }
        assertEquals(0,trusted.lines().get(0).originalLineTotal().compareTo(
                quote.total().multiply(BigDecimal.valueOf(quote.quantity()))));
        return ServerCustomOrderDataService.saveCustomOrder(c,trusted,true);
    }

    private static void assertMoney(int expected,BigDecimal actual) {
        assertEquals(0,BigDecimal.valueOf(expected).compareTo(actual));
    }

    private static long stock(Connection c,int product) throws SQLException {
        return scalar(c,"SELECT quantity_on_hand FROM inventory WHERE location_id=991 AND product_id="+product);
    }

    private static long scalar(Connection c,String sql) throws SQLException {
        try (var statement=c.createStatement();var rows=statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private static void sql(Connection c,String sql) throws SQLException {
        try (var statement=c.createStatement()) { statement.execute(sql); }
    }
}
