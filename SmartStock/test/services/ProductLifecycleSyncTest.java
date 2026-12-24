package services;

import java.sql.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static services.CrossStoreProductSyncTest.row;

class ProductLifecycleSyncTest {
    @Test void inventorySkipsArchivedRowsAndAcceptsLegacySnapshots() {
        assertFalse(CrossStoreInventoryService.visibleInInventory(row("{is_active:false}")));
        assertFalse(CrossStoreInventoryService.visibleInInventory(row("{is_active:'f'}")));
        assertTrue(CrossStoreInventoryService.visibleInInventory(row("{is_active:'true'}")));
        assertTrue(CrossStoreInventoryService.visibleInInventory(row("{}")));
    }

    // Disposable loopback PostgreSQL only. Never use the configured store database.
    @Test
    @EnabledIfEnvironmentVariable(named="SMARTSTOCK_ARCHIVE_TEST_PASSWORD",matches=".+")
    void replaysMissedActionsByIdentityAndPreservesStockAndLaterDecisions() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:56549/archive_test","postgres",
                System.getenv("SMARTSTOCK_ARCHIVE_TEST_PASSWORD")); var s = c.createStatement()) {
            s.execute("CREATE SCHEMA storefront");
            try {
                s.execute("CREATE TABLE storefront.products(product_id int,published boolean,featured boolean,updated_at timestamptz)");
                s.execute("INSERT INTO storefront.products VALUES(42,true,true,now())");
                s.execute("CREATE TEMP TABLE products(product_id int, catalog_uid uuid,sku text,is_active boolean,archived_at timestamptz,archive_reason text,archived_by_user_id int,price int)");
                s.execute("CREATE TEMP TABLE inventory(product_id int,quantity_on_hand int)");
                s.execute("CREATE TEMP TABLE product_lifecycle_audit(product_id int,location_id int,created_at timestamptz)");
                s.execute("SET search_path TO storefront");
                s.execute("CREATE FUNCTION storefront.canonical_product_id(int) RETURNS int LANGUAGE sql AS 'SELECT $1'");
                s.execute("INSERT INTO products VALUES(42,'11111111-1111-1111-1111-111111111111','CUP',true,null,null,null,350),(7,gen_random_uuid(),'OTHER',true,null,null,null,100)");
                s.execute("INSERT INTO inventory VALUES(42,1)");
                var products = List.of(row("{product_id:7,catalog_uid:'11111111-1111-1111-1111-111111111111',sku:'CUP',is_active:false}"));
                var archive = row("{product_id:7,location_id:2,action_type:'ARCHIVE',reason:'retired',created_at:'2026-12-23 11:08:10-04'}");
                var restore = row("{product_id:7,location_id:2,action_type:'RESTORE',created_at:'2026-12-23 12:00:00-04'}");
                assertEquals(0,ProductLifecycleSync.reconcile(c,1,2,products,List.of(archive)));
                s.execute("UPDATE inventory SET quantity_on_hand=0");
                assertEquals(1,ProductLifecycleSync.reconcile(c,1,2,products,List.of(archive)));
                assertEquals(0,ProductLifecycleSync.reconcile(c,1,2,products,List.of(archive)));
                try (var r = s.executeQuery("""
                        SELECT 1 FROM products p JOIN storefront.products w USING(product_id)
                        WHERE NOT p.is_active AND p.price=350 AND p.archive_reason='retired'
                          AND NOT w.published AND NOT w.featured
                          AND EXISTS(SELECT 1 FROM products WHERE product_id=7 AND is_active)
                        """)) { assertTrue(r.next()); }
                products.get(0).addProperty("is_active",true);
                assertEquals(1,ProductLifecycleSync.reconcile(c,1,2,products,List.of(restore,archive)));
                assertEquals(0,ProductLifecycleSync.reconcile(c,1,2,products,List.of(archive)));
                products.get(0).addProperty("is_active",false);
                s.execute("INSERT INTO product_lifecycle_audit VALUES(42,1,'2026-12-23 13:00:00-04')");
                assertEquals(0,ProductLifecycleSync.reconcile(c,1,2,products,List.of(archive)));
            } finally {
                s.execute("DROP SCHEMA storefront CASCADE");
            }
        }
    }
}
