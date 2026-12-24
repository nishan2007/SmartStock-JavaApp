package services;

import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PermanentCustomSkuIntegrationTest {
    private static String scalar(Statement s, String sql) throws SQLException {
        try (var rs=s.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getString(1);
        }
    }

    private static void scan(Connection c, String code, int id) throws SQLException {
        var result=LanApiServer.resolveCatalogIdentifier(c,1,code);
        assertEquals("MATCH",result.get("status"),code);
        var row=(Map<?,?>)((List<?>)result.get("products")).get(0);
        assertEquals(id,row.get("productId"));
    }

    @Test void keepsAssignedCodesAndRecoversOnlyUnambiguousLabels() throws Exception {
        String url=System.getProperty("smartstock.sku.test.jdbc","");
        assumeTrue(!url.isBlank());
        try(var c=DriverManager.getConnection(url,"sku_test",System.getenv().getOrDefault("SMARTSTOCK_SKU_TEST_PASSWORD",""));var s=c.createStatement()) {
            if (scalar(s,"SELECT to_regclass('public.products')")==null) SchemaContractService.installLocalBaseline(c);
            c.setAutoCommit(false);
            try {
                s.execute("""
                    INSERT INTO custom_order_items(custom_item_id,item_name,fixed_price,sell_in_pos,has_variants)
                    VALUES (701,'Pen',5,true,false),(702,'The Pen',6,true,true);
                    INSERT INTO custom_order_item_variants(custom_item_id,custom_variant_id,variant_name,fixed_price)
                    VALUES (702,703,'Red',7);
                    """);
                String item=scalar(s,"SELECT sku FROM custom_order_items WHERE custom_item_id=701");
                String variant=scalar(s,"SELECT sku FROM custom_order_item_variants WHERE custom_variant_id=703");
                assertEquals("PEN-0001",item);
                assertNotNull(variant);
                s.execute("""
                    UPDATE custom_order_items SET item_name=item_name WHERE custom_item_id=701;
                    UPDATE custom_order_items SET item_name='Changed'||custom_item_id,sku=NULL WHERE custom_item_id IN (701,702);
                    UPDATE custom_order_item_variants SET variant_name='Blue',sku='OTHER' WHERE custom_variant_id=703;
                    ALTER TABLE quotation_lines RENAME TO original_quotes;
                    CREATE TABLE public.quotation_lines(custom_item_id bigint,custom_variant_id bigint,sku text);
                    INSERT INTO quotation_lines VALUES (702,703,'FAM-0001');
                    ALTER TABLE sale_items RENAME TO original_sales;
                    CREATE TABLE public.sale_items(custom_item_id bigint,custom_variant_id bigint,sku_snapshot text);
                    INSERT INTO sale_items VALUES (701,NULL,'OLD-0001'),(701,NULL,'OLD-0001'),(702,703,'RED-0003'),
                        (701,NULL,'BAD-0001'),(702,703,'BAD-0001'),(701,NULL,'USED-0001');
                    UPDATE custom_order_item_variants SET barcode='used0001' WHERE custom_variant_id=703;
                    """);
                for(int i=0;i<2;i++) SqlScriptRunner.runResource(c,"database/migrations/v1_after/20261222130000_permanent_custom_skus.sql");
                assertEquals(item,scalar(s,"SELECT sku FROM custom_order_items WHERE custom_item_id=701"));
                assertEquals(variant,scalar(s,"SELECT sku FROM custom_order_item_variants WHERE custom_variant_id=703"));
                assertEquals("1",scalar(s,"SELECT count(*) FROM custom_order_item_barcodes WHERE custom_item_id=701"));
                assertEquals("702",scalar(s,"SELECT custom_item_id FROM custom_order_item_barcodes WHERE barcode='FAM-0001'"));
                var family=LanApiServer.resolveCatalogIdentifier(c,1,"FAM0001");
                assertEquals("VARIANT_CHOICES",family.get("status"));
                assertEquals(1,((List<?>)family.get("products")).size());
                scan(c,item,-701);
                scan(c,variant,-1000000703);
                scan(c,"old0001",-701);
                scan(c,"RED-0003",-1000000703);
                scan(c,"USED-0001",-1000000703);
                for(String code:List.of("BAD-0001","Changed701","OLD-000"))
                    assertEquals("NOT_FOUND",LanApiServer.resolveCatalogIdentifier(c,1,code).get("status"));
                s.execute("INSERT INTO custom_order_item_barcodes(custom_item_id,barcode) VALUES (702,'"+item+"')");
                var shared=LanApiServer.resolveCatalogIdentifier(c,1,item);
                assertEquals("AMBIGUOUS",shared.get("status"));
                assertEquals(java.util.Set.of(-701,-1000000703),((List<?>)shared.get("products")).stream()
                        .map(row->((Map<?,?>)row).get("productId")).collect(java.util.stream.Collectors.toSet()));
                s.execute("""
                    INSERT INTO locations(location_id,name) VALUES(910,'Scan A'),(911,'Scan B');
                    INSERT INTO roles(role_id,role_name) VALUES(910,'Scan test');
                    INSERT INTO role_permissions(role_id,permission_id) SELECT 910,permission_id FROM permissions;
                    INSERT INTO users(user_id,username,full_name,role_id) VALUES(910,'scan_test','Scan test',910);
                    INSERT INTO user_locations(user_id,location_id) VALUES(910,910),(910,911);
                    """);
                String compact=item.replace("-","").toLowerCase(java.util.Locale.ROOT);
                assertEquals(2,LanInventoryService.receivingSearch(c,compact,910,910,true).size());
                assertEquals(2,LanTransferService.products(c,compact,910,910).size());
                assertEquals(2,ServerCustomOrderDataService.searchCustomItems(c,compact).stream()
                        .filter(ServerCustomOrderDataService.ItemSearchOption::exactCode).count());
                assertNull(ServerCustomOrderDataService.lookupCustomItem(c,compact));
                s.execute("INSERT INTO custom_order_item_barcodes(custom_item_id,barcode) VALUES (701,'BPS-0001')");
                var hidden=LanApiServer.resolveCatalogIdentifier(c,1," bps 0001 ");
                assertEquals("AMBIGUOUS",hidden.get("status"));
                assertEquals(1,((List<?>)hidden.get("products")).size());
                s.execute("UPDATE custom_order_item_variant_barcodes SET barcode='RED0003' WHERE custom_variant_id=703");
                assertEquals("RED-0004",scalar(s,"INSERT INTO custom_order_items(item_name) VALUES ('Red') RETURNING sku"));
                assertEquals("OLD-0002",scalar(s,"INSERT INTO custom_order_items(item_name) VALUES ('Old') RETURNING sku"));
            } finally { c.rollback(); }
        }
    }
}
