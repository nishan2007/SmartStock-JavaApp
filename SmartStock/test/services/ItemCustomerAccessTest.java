package services;

import com.google.gson.JsonObject;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

class ItemCustomerAccessTest {
    @Test void independentVariantsAndVirtualPosIds() {
        var f=new ItemCustomerAccess.Filter(Set.of(10L),Set.of(21L),Set.of(31L),Set.of(22L));
        assertFalse(f.product(10));
        assertTrue(f.product(11));
        assertFalse(f.product(-21));
        assertTrue(f.visible(21,true));
        assertFalse(f.visible(22,true));
        assertFalse(f.product(-1_000_000_031));
        assertTrue(f.product(-1_000_000_032));
        assertTrue(f.line(null,21L,32L,null));
        assertFalse(f.line(null,23L,31L,null));
        var part=new CustomOrderQuickPicks.Part(10,"Black","B",1,java.math.BigDecimal.ONE);
        assertFalse(f.quick(new CustomOrderQuickPicks.Quote(1,"Kit",List.of(part),List.of(),"v",1)));
    }

    @Test
    @EnabledIfSystemProperty(named="smartstock.test.accessUrl",
            matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/item_access_test")
    void freshStoreAndAccessChanges() throws Exception {
        try(var c=DriverManager.getConnection(System.getProperty("smartstock.test.accessUrl"),"postgres","")){
            try(var probe=c.createStatement();var rs=probe.executeQuery("SELECT to_regclass('public.smartstock_schema_metadata') IS NULL")){
                rs.next();
                if(rs.getBoolean(1))SchemaContractService.installLocalBaseline(c);
            }
            c.setAutoCommit(false);
            try(var s=c.createStatement()){
                s.execute("DROP TABLE item_customer_accounts,item_customer_types,item_customer_rules");
                SqlScriptRunner.runResource(c,"database/migrations/v1_after/20261227120000_item_customer_access.sql");
                SqlScriptRunner.runResource(c,"database/migrations/v1_after/20261227120000_item_customer_access.sql");
                s.execute("INSERT INTO customer_types(customer_type_id,name) VALUES (901,'Trade test')");
                s.execute("""
                    INSERT INTO customer_accounts(customer_id,name,account_number,customer_type_id)
                    VALUES (901,'Individual','CA-901',NULL),(902,'Trade','CA-902',901),(903,'Other','CA-903',NULL)
                    """);
                s.execute("INSERT INTO products(product_id,name,sku) VALUES (911,'Black','TEST-B'),(912,'Navy','TEST-N')");
                s.execute("INSERT INTO custom_order_items(custom_item_id,item_name,has_variants) VALUES (921,'Shirt',true)");
                s.execute("INSERT INTO custom_order_item_variants(custom_variant_id,custom_item_id,variant_name) VALUES (931,921,'Black'),(932,921,'Navy')");
                var rule=new ItemCustomerAccess.Rule(true,Set.of(901),Set.of(901));
                var body=new JsonObject();
                body.add("customerAccess",LanJson.create().toJsonTree(rule));
                assertTrue(ItemCustomerAccess.filter(c,null).product(911));
                ItemCustomerAccess.save(c,"product",911,body);
                ItemCustomerAccess.save(c,"item",921,body);
                ItemCustomerAccess.save(c,"variant",931,body);
                ItemCustomerAccess.save(c,"product",911,new JsonObject());
                assertEquals(rule,ItemCustomerAccess.editor(c,"product",911).rule());
                for(Integer id:new Integer[]{null,901,902,903}){
                    boolean eligible=id!=null && id!=903;
                    var f=ItemCustomerAccess.filter(c,id);
                    assertEquals(eligible,f.product(911));
                    assertEquals(eligible,f.custom(921L,931L));
                    assertTrue(f.custom(921L,932L));
                    assertTrue(f.product(912));
                    assertTrue(f.visible(921,true));
                }
                var variants=CustomOrderWebIntake.class.getDeclaredMethod("variants",java.sql.Connection.class,int.class,JsonObject.class);
                variants.setAccessible(true);
                var lookup=new JsonObject();
                lookup.addProperty("source","CATALOG");
                lookup.addProperty("itemId","921");
                var json=LanJson.create();
                var walkIn=json.toJsonTree(variants.invoke(null,c,1,lookup)).getAsJsonObject().getAsJsonArray("variants");
                assertEquals(1,walkIn.size());
                assertEquals(932,walkIn.get(0).getAsJsonObject().get("id").getAsInt());
                lookup.addProperty("customerId",902);
                assertEquals(2,json.toJsonTree(variants.invoke(null,c,1,lookup)).getAsJsonObject().getAsJsonArray("variants").size());
                var line=LanJson.create().fromJson("{'customItemId':921,'customVariantId':931,'itemName':'Black'}",
                        ServerCustomOrderDataService.OrderLineRequest.class);
                ItemCustomerAccess.checkLines(c,902,List.of(line));
                var missing=json.fromJson("{'customItemId':921,'itemName':'Shirt'}",ServerCustomOrderDataService.OrderLineRequest.class);
                assertThrows(ItemCustomerAccess.Denied.class,()->ItemCustomerAccess.checkLines(c,902,List.of(missing)));
                var unrelated=json.fromJson("{'customItemId':922,'customVariantId':932,'itemName':'Shirt'}",ServerCustomOrderDataService.OrderLineRequest.class);
                assertThrows(ItemCustomerAccess.Denied.class,()->ItemCustomerAccess.checkLines(c,902,List.of(unrelated)));
                s.execute("UPDATE customer_accounts SET customer_type_id=NULL WHERE customer_id=902");
                assertThrows(SQLException.class,()->ItemCustomerAccess.checkLines(c,902,List.of(line)));
                s.execute("DELETE FROM item_customer_accounts");
                s.execute("DELETE FROM item_customer_types");
                assertFalse(ItemCustomerAccess.filter(c,901).product(911));
                body.add("customerAccess",LanJson.create().toJsonTree(new ItemCustomerAccess.Rule(false,Set.of(),Set.of())));
                ItemCustomerAccess.save(c,"product",911,body);
                assertTrue(ItemCustomerAccess.filter(c,null).product(911));
            } finally {c.rollback();}
        }
    }
}
