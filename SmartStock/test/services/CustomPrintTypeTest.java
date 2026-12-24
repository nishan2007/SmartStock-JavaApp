package services;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static services.StorefrontService.execute;
import static services.CustomPrintType.*;

class CustomPrintTypeTest {
    private static JsonObject item(String types) {
        var value = new JsonObject();
        value.addProperty("itemId", 901001);
        value.add("printTypes", JsonParser.parseString(types));
        return value;
    }

    @Test void rejectsMalformedUnknownAndDuplicateMethods() {
        for (String bad : List.of("null","42","[true]","[1]","['SHIRTS']","['HTV','HTV']"))
            assertThrows(IllegalArgumentException.class, () -> CustomPrintType.read(item(bad)));
        assertThrows(IllegalArgumentException.class, () -> CustomPrintType.read(new JsonObject()));
        assertTrue(CustomPrintType.read(item("[]")).isEmpty());
    }

    @Test void upgradeAndEditsPreserveDesignerAndWebsiteGrouping() throws Exception {
        String url = System.getProperty("storefront.test.admin","");
        assumeTrue(!url.isBlank());
        assertEquals("jdbc:postgresql://127.0.0.1:55439/postgres",url);
        String db = "method_test_" + UUID.randomUUID().toString().replace("-","");
        try (var root = DriverManager.getConnection(url,"storefront_test","")) {
            execute(root,"CREATE DATABASE " + db);
            try (var c = DriverManager.getConnection(url.replace("/postgres","/"+db),"storefront_test","")) {
                SchemaContractService.installLocalBaseline(c);
                execute(c, "DROP TABLE storefront.custom_item_print_types");
                execute(c, "DELETE FROM storefront.schema_version WHERE version=19");
                execute(c, "INSERT INTO locations(location_id,name) VALUES(901001,'Method test')");
                execute(c, """
                    INSERT INTO custom_order_items(custom_item_id,item_name,product_type,pricing_type,is_active,is_archived,is_shirt,is_sublimation)
                    VALUES (901001,'Polo','INVENTORY','VARIABLE',true,false,true,false),
                           (901002,'Sash','INVENTORY','VARIABLE',true,false,false,false),
                           (901003,'Tea cup','INVENTORY','VARIABLE',true,false,false,true),
                           (901004,'Customer Item','SERVICE','VARIABLE',true,false,false,false)
                    """);
                StorefrontSchema.ensure(c);
                var state = LanCustomOrderCatalogAdminService.load(c,901001);
                var json = LanJson.create();
                var copy = json.fromJson(json.toJson(state),LanCustomOrderCatalogAdminService.State.class);
                assertEquals(Set.of(HTV,EMBROIDERY,TRANSFER_PAPER,SCREEN_PRINTING),Set.copyOf(copy.methods(901001)));
                assertEquals(Set.of(HTV,EMBROIDERY,TRANSFER_PAPER),Set.copyOf(copy.methods(901002)));
                assertEquals(List.of(SUBLIMATION),copy.methods(901003));
                assertTrue(copy.methods(901004).isEmpty());
                var request = new JsonObject();
                request.add("item",item("['DTF','SUBLIMATION']"));
                LanCustomOrderCatalogAdminService.mutate(c,"SAVE_PRINT_TYPES",request,901001);
                var saved = LanCustomOrderCatalogAdminService.load(c,901001);
                assertEquals(Set.of(DTF,SUBLIMATION),Set.copyOf(saved.methods(901001)));
                assertEquals(json.toJsonTree(state.items()),json.toJsonTree(saved.items()));
                request.add("item",item("[]"));
                LanCustomOrderCatalogAdminService.mutate(c,"SAVE_PRINT_TYPES",request,901001);
                StorefrontSchema.ensure(c);
                assertFalse(CustomPrintType.load(c).containsKey(901001L));
                var detail = json.toJsonTree(saved.items().stream().filter(i->i.itemId()==901001).findFirst().orElseThrow()).getAsJsonObject();
                detail.addProperty("itemType","Shirt");
                detail.addProperty("brand","Generic");
                detail.add("printTypes",JsonParser.parseString("['EMBROIDERY','HTV']"));
                request.add("item",detail);
                LanCustomOrderCatalogAdminService.mutate(c,"SAVE_ITEM_WITH_PRINT_TYPES",request,901001);
                detail.remove("printTypes");
                LanCustomOrderCatalogAdminService.mutate(c,"SAVE_ITEM",request,901001);
                assertEquals(Set.of(EMBROIDERY,HTV),Set.copyOf(CustomPrintType.load(c).get(901001L)));
                assertTrue(CompanyBackupService.buildBackupData(c).sql().contains("custom_item_print_types"));
            } finally {
                execute(root,"DROP DATABASE "+db+" WITH (FORCE)");
            }
        }
    }
}
