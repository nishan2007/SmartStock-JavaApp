package services;

import com.google.gson.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

class CustomCatalogSyncTest {
    private static JsonObject row(String json) { return JsonParser.parseString(json).getAsJsonObject(); }

    private final JsonObject shirt = row("""
            {"custom_item_id":"91","sku":"RIV-0001","item_name":"Dark Grey rivers","has_variants":"t",
             "is_active":"t","is_archived":"f","sell_in_pos":"t","is_shirt":"t","brand_id":"99","quantity_on_hand":"502"}
            """);
    private final JsonObject size = row("""
            {"custom_item_id":91,"custom_variant_id":92,"sku":"RIV-0002","variant_name":"Large",
             "quantity_on_hand":42,"reorder_level":9,"sold_quantity":20,"barcode":"12345678","fixed_price":200}
            """);
    private final Map<String,List<JsonObject>> tables = new HashMap<>(Map.of(
            "custom_order_items", List.of(shirt),
            "custom_order_item_variants",List.of(size),
            "custom_order_item_barcodes",List.of(row("{custom_item_id:91,barcode:'12345679'}")),
            "custom_order_item_variant_barcodes",List.of(row("{custom_variant_id:92,barcode:'12345680'}")),
            "item_brands",List.of(row("{brand_id:99,name:'RIVERS'}"))));
    private final CrossStoreProductSyncService.CatalogSource source = new CrossStoreProductSyncService.CatalogSource() {
        public Instant completedAt() { return Instant.now(); }
        public List<JsonObject> rows(String table) { return Objects.requireNonNull(tables.get(table)); }
    };

    @Test void permitsOnlyVerifiedPublicLegacyPhotoCategories() {
        var local = row("{category:'PRODUCT',access_level:'PUBLIC'}");
        var incoming = row("{category:'CUSTOM_ITEM',access_level:'PUBLIC'}");
        assertFalse(ProductImageIdentity.compatibleCategory(local,incoming));
        local.addProperty("sha256","a".repeat(64));
        incoming.addProperty("sha256","b".repeat(64));
        assertFalse(ProductImageIdentity.compatibleCategory(local,incoming));
        incoming.addProperty("sha256","A".repeat(64));
        assertTrue(ProductImageIdentity.compatibleCategory(local,incoming));
        assertFalse(ProductImageIdentity.compatibleCategory(incoming,local));
        incoming.addProperty("category","CUSTOM_VARIANT");
        assertTrue(ProductImageIdentity.compatibleCategory(local,incoming));
        incoming.addProperty("access_level","AUTHENTICATED");
        assertFalse(ProductImageIdentity.compatibleCategory(local,incoming));
    }

    @Test void legacyVariantIdentityMustAgreeBeforeImportingPhotos() throws Exception {
        assertTrue(BarcodeNormalizer.reusedLabel("spsp-0004"));
        assertTrue(BarcodeNormalizer.reusedLabel("2020-0001"));
        assertFalse(BarcodeNormalizer.reusedLabel("GRGR-0015"));
        var local=size.deepCopy();
        local.addProperty("created_at","2026-09-25T13:50:41.490223Z");
        var other=local.deepCopy();
        other.addProperty("created_at","2026-09-25 09:50:41.490223-04");
        assertTrue(CustomCatalogPhotos.same(local,other,true));
        other.addProperty("barcode","99999999");
        assertFalse(CustomCatalogPhotos.same(local,other,true));
        other.remove("barcode"); local.remove("barcode");
        other.addProperty("color","Blue");
        assertFalse(CustomCatalogPhotos.same(local,other,true));
        assertTrue(CustomCatalogPhotos.expands(Set.of("old"),Set.of("new","old")));
        assertFalse(CustomCatalogPhotos.expands(Set.of("old"),Set.of("new","other")));
        assertFalse(CustomCatalogPhotos.expands(Set.of("old","new"),Set.of("old")));
    }

    @Test void keepsVariantsAndLabelsButDropsSourceKeysAndStock() throws Exception {
        assertTrue(CustomCatalogSync.flag(shirt,"is_active"));
        assertFalse(CustomCatalogSync.flag(shirt,"is_archived"));
        var plan = CustomCatalogSync.plan(source,shirt);
        assertEquals(2,plan.entries().size());
        assertEquals(List.of("12345679"),plan.entries().get(0).extras());
        assertEquals(List.of("12345680"),plan.entries().get(1).extras());
        assertEquals("RIV-0002",plan.entries().get(1).row().get("sku").getAsString());
        for (var entry : plan.entries())
            for (String key : List.of("custom_item_id","custom_variant_id","quantity_on_hand","sold_quantity","reorder_level"))
                assertFalse(entry.row().has(key));
        assertEquals(502,shirt.get("quantity_on_hand").getAsInt());
        tables.put("custom_order_item_variants",List.of());
        assertThrows(SQLException.class,()->CustomCatalogSync.plan(source,shirt));
    }

    private static Connection isolatedStore() throws SQLException {
        String url="jdbc:postgresql://127.0.0.1:"+System.getenv("SMARTSTOCK_TEST_CUSTOM_PG_PORT")+"/custom_sync_test";
        Connection c=DriverManager.getConnection(url,"testonly",System.getenv("PGPASSWORD"));
        try(var s=c.createStatement()){
            for(String table:List.of("custom_order_items","custom_order_item_variants","custom_item_inventory",
                    "custom_order_item_barcodes","image_assets","image_sync_state"))
                s.execute("CREATE TEMP TABLE "+table+" (LIKE public."+table+" INCLUDING ALL)");
        }
        return c;
    }

    private void pull(Connection from,Connection to,int destination) throws SQLException {
        for(String table:List.of("custom_order_items","custom_order_item_barcodes","image_assets")){
            var values=new ArrayList<JsonObject>();
            try(var s=from.createStatement();var r=s.executeQuery("SELECT * FROM "+table)){
                while(r.next()){
                    var value=new JsonObject();
                    for(int i=1;i<=r.getMetaData().getColumnCount();i++)
                        if (r.getString(i)!=null) value.addProperty(r.getMetaData().getColumnName(i),r.getString(i));
                    values.add(value);
                }
            }
            tables.put(table,values);
        }
        String result=CustomCatalogSync.reconcile(to,destination,3-destination,source);
        assertTrue(result.isEmpty() || result.contains("pending=0"),result);
    }

    @Test @EnabledIfEnvironmentVariable(named="SMARTSTOCK_TEST_CUSTOM_PG_PORT",matches="[0-9]+")
    void twoIndependentStoresExchangeOrderedGalleriesAndArchives() throws Exception {
        try(var sk=isolatedStore();var rh=isolatedStore();var a=sk.createStatement();var b=rh.createStatement()){
            String sku="ROUNDTRIP-1";
            a.execute("INSERT INTO custom_order_items(item_name,sku,quantity_on_hand) VALUES ('Gallery shirt','"+sku+"',6)");
            for(int n=1;n<=3;n++){
                String asset=UUID.randomUUID().toString();
                a.execute("INSERT INTO image_assets(asset_id,category,access_level,lifecycle_status,cloud_status,cloud_provider,bucket_name,object_path,sha256) "+
                        "VALUES ('"+asset+"','CUSTOM_ITEM','PUBLIC','ACTIVE','PRESENT','SUPABASE','Product Images','test/"+asset+"','"+String.valueOf(n).repeat(64)+"')");
                String ref="smartstock-asset:"+asset;
                a.execute("UPDATE custom_order_items SET "+(n==1?"image_url='"+ref+"'":
                        "additional_image_urls=additional_image_urls||jsonb_build_array('"+ref+"'::text)"));
            }
            pull(sk,rh,2);
            pull(rh,sk,1);
            var first=CustomCatalogPhotos.read(sk,sku,false).get(0);
            var second=CustomCatalogPhotos.read(rh,sku,false).get(0);
            assertNotEquals(first.get("custom_item_id"),second.get("custom_item_id"));
            assertEquals(0,second.get("quantity_on_hand").getAsInt());
            assertEquals(first.get("additional_image_urls"),second.get("additional_image_urls"));
            b.execute("UPDATE custom_order_items SET image_url=additional_image_urls->>1,"+
                    "additional_image_urls=jsonb_build_array(image_url,additional_image_urls->>0),item_name='New gallery',size='XL',is_archived=true");
            pull(sk,rh,2); // An old peer copy must not undo the local change.
            pull(rh,sk,1);
            first=CustomCatalogPhotos.read(sk,sku,false).get(0);
            assertTrue(CustomCatalogSync.flag(first,"is_archived"));
            assertEquals(second.getAsJsonArray("additional_image_urls").get(1),first.get("image_url"));
            assertEquals(second.get("image_url"),first.getAsJsonArray("additional_image_urls").get(0));
            assertEquals("New gallery",first.get("item_name").getAsString());
            assertEquals("XL",first.get("size").getAsString());
            assertEquals(6,first.get("quantity_on_hand").getAsInt());
            pull(sk,rh,2);
            a.execute("UPDATE custom_order_items SET additional_image_urls='[]',size=NULL,is_archived=false");
            pull(sk,rh,2);
            pull(rh,sk,1);
            second=CustomCatalogPhotos.read(rh,sku,false).get(0);
            assertFalse(CustomCatalogSync.flag(second,"is_archived"));
            assertTrue(second.get("size").isJsonNull());
            assertTrue(second.getAsJsonArray("additional_image_urls").isEmpty());
        }
    }

    /** Run against an isolated fresh local baseline, never a store database. */
    @Test @EnabledIfEnvironmentVariable(named="SMARTSTOCK_TEST_CUSTOM_PG_PORT",matches="[0-9]+")
    void additiveImportAndRetry() throws Exception {
        String url = "jdbc:postgresql://127.0.0.1:"+System.getenv("SMARTSTOCK_TEST_CUSTOM_PG_PORT")+"/custom_sync_test";
        try (var c=DriverManager.getConnection(url,"testonly",System.getenv("PGPASSWORD")); var s=c.createStatement()) {
            s.execute("INSERT INTO locations(location_id,name,receipt_store_code) VALUES(1,'Skeldon','0001'),(2,'Rosehall','0002')");
            assertEquals(2,CustomCatalogSync.sourceLocation(c,1));
            assertEquals(1,CustomCatalogSync.sourceLocation(c,2));
            assertNull(CustomCatalogSync.sourceLocation(c,99));
            var cup = row("{custom_item_id:179,item_name:'15 Oz Tea Cup',sku:'1OTC-0001',is_active:true,quantity_on_hand:20,sell_in_pos:true}");
            tables.put("custom_order_items",List.of(cup));
            assertEquals("; custom items added=1, pending=0",CustomCatalogSync.reconcile(c,1,2,source));
            assertEquals("",CustomCatalogSync.reconcile(c,2,1,source));
            try (var r=s.executeQuery("""
                    SELECT a.quantity_on_hand FROM custom_order_items i JOIN custom_item_inventory a USING(custom_item_id)
                    WHERE i.sku='1OTC-0001' AND i.sell_in_pos AND a.location_id=1
                    """)) {
                assertTrue(r.next());
                assertEquals(0,r.getInt(1));
                assertFalse(r.next());
            }
            s.execute("INSERT INTO item_brands(brand_id,name) VALUES(99,'Other')");
            s.execute("INSERT INTO custom_order_items(custom_item_id,item_name,sku,barcode,quantity_on_hand) VALUES(91,'Local','LOC-0001','87654321',7)");
            var conflict = row("{custom_item_id:90,item_name:'Blocked',sku:'BLK-0001',barcode:'87654321',is_active:true}");
            var archived = row("{custom_item_id:89,item_name:'Archived',sku:'ARC-0001',is_active:true,is_archived:'t'}");
            var inactive = row("{custom_item_id:88,item_name:'Inactive',sku:'INA-0001',is_active:'f'}");
            tables.put("custom_order_items",List.of(conflict,archived,inactive,shirt));
            size.remove("variant_name");
            assertEquals("; custom items added=0, pending=2",CustomCatalogSync.reconcile(c,2,1,source));
            size.addProperty("variant_name","Large");
            assertEquals("; custom items added=1, pending=1",CustomCatalogSync.reconcile(c,2,1,source));
            s.execute("UPDATE custom_variant_inventory SET quantity_on_hand=5");
            assertEquals("; custom items added=0, pending=1",CustomCatalogSync.reconcile(c,2,1,source));
            try(var rs=s.executeQuery("SELECT created_at FROM custom_order_items WHERE sku='RIV-0001'")){
                rs.next();shirt.addProperty("created_at",rs.getTimestamp(1).toInstant().toString());
            }
            try(var rs=s.executeQuery("SELECT created_at FROM custom_order_item_variants WHERE sku='RIV-0002'")){
                rs.next();size.addProperty("created_at",rs.getTimestamp(1).toInstant().toString());
            }
            size.addProperty("is_active",true);
            var extra=row("{custom_item_id:91,custom_variant_id:103,sku:'RIV-0003',variant_name:'Small',quantity_on_hand:12,is_active:true}");
            extra.addProperty("created_at","2026-01-01T00:00:00Z");
            var disputed=size.deepCopy();
            disputed.addProperty("sku","LEGACY-1");
            tables.put("custom_order_item_variants",List.of(disputed,extra));
            assertThrows(SQLException.class,()->CustomCatalogPhotos.refresh(c,2,1,source,shirt));
            try (var rs=s.executeQuery("""
                    SELECT v.quantity_on_hand,z.quantity_on_hand,v.sold_quantity,z.sold_quantity
                    FROM custom_order_item_variants v JOIN custom_variant_inventory z USING(custom_variant_id)
                    WHERE v.sku='RIV-0003' AND z.location_id=2
                    """)) {
                assertTrue(rs.next());
                for (int n=1;n<=4;n++) assertEquals(0,rs.getInt(n));
                assertFalse(rs.next());
            }
            size.addProperty("size","XL");
            tables.put("custom_order_item_variants",List.of(size,extra));
            s.execute("UPDATE custom_order_items SET quantity_on_hand=7 WHERE sku='RIV-0001'");
            assertThrows(SQLException.class,()->CustomCatalogPhotos.refresh(c,2,1,source,shirt));
            try(var rs=s.executeQuery("""
                    SELECT i.quantity_on_hand,v.size FROM custom_order_items i
                    JOIN custom_order_item_variants v USING(custom_item_id) WHERE v.sku='RIV-0002'
                    """)){
                assertTrue(rs.next()); assertEquals(7,rs.getInt(1)); assertNull(rs.getString(2));
            }
            s.execute("UPDATE custom_order_items SET quantity_on_hand=0 WHERE sku='RIV-0001'");
            assertTrue(CustomCatalogPhotos.refresh(c,2,1,source,shirt));
            size.addProperty("size","XXL");
            assertFalse(CustomCatalogPhotos.refresh(c,2,1,source,shirt));
            try(var rs=s.executeQuery("SELECT size FROM custom_order_item_variants WHERE sku='RIV-0002'")){
                assertTrue(rs.next()); assertEquals("XL",rs.getString(1));
            }
            var photo=row("{category:'CUSTOM_VARIANT',access_level:'PUBLIC',lifecycle_status:'ACTIVE',cloud_status:'PRESENT',cloud_provider:'SUPABASE',bucket_name:'Product Images',object_path:'test/large.jpg'}");
            String asset=UUID.randomUUID().toString();
            photo.addProperty("asset_id",asset);
            photo.addProperty("sha256","a".repeat(64));
            tables.put("image_assets",List.of(photo));
            size.addProperty("image_url","smartstock-asset:"+asset);
            assertTrue(CustomCatalogPhotos.refresh(c,2,1,source,shirt));
            assertFalse(CustomCatalogPhotos.refresh(c,2,1,source,shirt));
            try(var rs=s.executeQuery("SELECT image_url FROM custom_order_item_variants WHERE sku='RIV-0002'")){
                assertTrue(rs.next()); assertEquals("smartstock-asset:"+asset,rs.getString(1));
            }
            try(var rs=s.executeQuery("SELECT quantity_on_hand FROM custom_order_item_variants WHERE sku='RIV-0003'")){
                assertTrue(rs.next()); assertEquals(0,rs.getInt(1));
            }
            try (var r=s.executeQuery("""
                    SELECT i.custom_item_id FROM custom_order_items i JOIN item_brands b USING(brand_id)
                    JOIN custom_order_item_variants v USING(custom_item_id)
                    JOIN custom_item_inventory a USING(custom_item_id)
                    JOIN custom_variant_inventory z USING(custom_variant_id)
                    JOIN custom_order_item_barcodes x USING(custom_item_id)
                    JOIN custom_order_item_variant_barcodes y USING(custom_variant_id)
                    WHERE i.sku='RIV-0001' AND b.name='RIVERS' AND i.sell_in_pos AND i.is_shirt
                    AND i.quantity_on_hand=0 AND a.quantity_on_hand=0 AND v.quantity_on_hand=0
                    AND v.sold_quantity=0 AND v.reorder_level=0 AND z.quantity_on_hand=5
                    AND x.barcode='12345679' AND y.barcode='12345680'
                    AND (SELECT count(*) FROM custom_order_items)=3
                    AND (SELECT quantity_on_hand FROM custom_order_items WHERE custom_item_id=91)=7
                    """)) {
                assertTrue(r.next());
                assertNotEquals(91,r.getLong(1));
                assertFalse(r.next());
            }
            for (int origin:List.of(1,2)) {
                int destination=3-origin;
                var current=CustomCatalogPhotos.read(c,"RIV-0001",false);
                var parent=current.get(0);
                var option=current.get(1);
                tables.put("custom_order_items",List.of(parent));
                tables.put("custom_order_item_variants",List.of(option));
                assertEquals("",CustomCatalogSync.reconcile(c,destination,origin,source));
                var replacement=photo.deepCopy();
                String id=UUID.randomUUID().toString();
                replacement.addProperty("asset_id",id);
                replacement.addProperty("object_path","test/"+id+".jpg");
                replacement.addProperty("sha256",(origin==1?"b":"c").repeat(64));
                parent.addProperty("item_name","Updated "+origin);
                option.addProperty("image_url","smartstock-asset:"+id);
                option.addProperty("fixed_price","210.0"+origin);
                assertTrue(CustomCatalogSync.reconcile(c,destination,origin,source).contains("pending=1"));
                tables.put("image_assets",List.of(photo,replacement));
                assertTrue(CustomCatalogSync.reconcile(c,destination,origin,source).contains("refreshed=1"));
                assertEquals("",CustomCatalogSync.reconcile(c,destination,origin,source));
                var actual=CustomCatalogPhotos.read(c,"RIV-0001",false);
                assertEquals(parent.get("item_name"),actual.get(0).get("item_name"));
                assertEquals(option.get("image_url"),actual.get(1).get("image_url"));
                assertEquals(option.get("fixed_price").getAsBigDecimal(),actual.get(1).get("fixed_price").getAsBigDecimal());
                parent.addProperty("is_archived",true);
                assertTrue(CustomCatalogPhotos.refresh(c,destination,origin,source,parent));
                assertTrue(CustomCatalogSync.flag(CustomCatalogPhotos.read(c,"RIV-0001",false).get(0),"is_archived"));
                parent.addProperty("is_archived",false);
                option.add("image_url",JsonNull.INSTANCE);
                assertTrue(CustomCatalogPhotos.refresh(c,destination,origin,source,parent));
                assertTrue(CustomCatalogPhotos.read(c,"RIV-0001",false).get(1).get("image_url").isJsonNull());
                s.execute("UPDATE custom_order_items SET item_name='Local rename' WHERE sku='RIV-0001'");
                assertFalse(CustomCatalogPhotos.refresh(c,destination,origin,source,parent));
                parent.addProperty("item_name","Competing rename");
                assertThrows(SQLException.class,()->CustomCatalogPhotos.refresh(c,destination,origin,source,parent));
                assertEquals("Local rename",CustomCatalogPhotos.read(c,"RIV-0001",false).get(0).get("item_name").getAsString());
                try(var r=s.executeQuery("SELECT sum(quantity_on_hand) FROM custom_variant_inventory")){
                    assertTrue(r.next());assertEquals(5,r.getInt(1));
                }
            }
        }
    }
}
