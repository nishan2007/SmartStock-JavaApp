package services;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import data.EnvironmentProfile;
import java.sql.*;
import java.util.*;

import static services.CrossStoreProductSyncService.text;

/** Replay explicit lifecycle decisions independently of ordinary product edit timestamps. */
final class ProductLifecycleSync {
    private static final String AUDIT = "product_lifecycle_audit";

    private ProductLifecycleSync() {}

    static void refresh(Connection c, int local, int origin, CloudSyncManifest manifest,
                        CrossStoreDelta.Download download) throws SQLException {
        if (EnvironmentProfile.active() != EnvironmentProfile.PRODUCTION
                || !Objects.equals(CustomCatalogSync.sourceLocation(c,local),origin)
                || !manifest.hasTable(AUDIT)) return;
        var actions = CrossStoreInventoryService.fetchTable(origin,manifest.snapshotGenerationId(),AUDIT);
        if (actions.size() != manifest.rowCount(AUDIT))
            throw new SQLException("Incomplete product lifecycle snapshot.");
        if (ServerRoleGuard.state() != ServerRoleGuard.State.PRIMARY)
            throw new SQLException("Store role changed during archive refresh.");
        var products = download.tables().get("products").values().stream().map(CrossStoreDelta.Row::data).toList();
        reconcile(c,local,origin,products,actions);
    }

    static int reconcile(Connection c, int local, int origin, List<JsonObject> products,
                         List<JsonObject> actions) throws SQLException {
        if (!c.getAutoCommit() || local == origin) throw new SQLException("Invalid archive sync context.");
        Map<String,JsonObject> byId = new HashMap<>();
        for (var product : products) {
            String uid = text(product,"catalog_uid");
            if (uid != null && !"SMARTSTOCK-MISC".equals(text(product,"sku")))
                byId.put(text(product,"product_id"),product);
        }
        JsonArray remote = new JsonArray();
        for (var action : actions) {
            if (!Integer.toString(origin).equals(text(action,"location_id"))) continue;
            var product = byId.get(text(action,"product_id"));
            if (product == null || text(product,"is_active") == null) continue;
            var row = action.deepCopy();
            row.addProperty("catalog_uid",text(product,"catalog_uid"));
            row.addProperty("source_active",CrossStoreInventoryService.visibleInInventory(product));
            remote.add(row);
        }
        c.setAutoCommit(false);
        try {
            try (var s = c.createStatement()) {
                s.execute("SET LOCAL lock_timeout='5s'");
                s.execute("SELECT pg_advisory_xact_lock(728493,0)");
            }
            int changed = apply(c,local,remote);
            c.commit();
            return changed;
        } catch (SQLException | RuntimeException failure) {
            c.rollback();
            throw failure;
        } finally {
            c.setAutoCommit(true);
        }
    }

    private static int apply(Connection c, int local, JsonArray remote) throws SQLException {
        // Recheck local decisions after locking each candidate, including concurrent restores.
        try (var candidates = c.prepareStatement("""
                WITH latest AS (
                    SELECT DISTINCT ON (catalog_uid) *
                    FROM jsonb_to_recordset(?::jsonb) AS a(catalog_uid uuid, action_type text,
                        created_at timestamptz, reason text, product_lifecycle_audit_id bigint, location_id int,
                        source_active boolean)
                    ORDER BY catalog_uid,created_at DESC,product_lifecycle_audit_id DESC
                )
                SELECT p.product_id,a.action_type,a.created_at,a.reason,a.location_id
                FROM latest a JOIN products p USING(catalog_uid)
                WHERE p.sku <> 'SMARTSTOCK-MISC' AND canonical_product_id(p.product_id)=p.product_id
                  AND a.source_active = (a.action_type='RESTORE')
                  AND ((a.action_type='ARCHIVE' AND p.is_active)
                    OR (a.action_type='RESTORE' AND NOT p.is_active AND p.archived_at <= a.created_at))
                ORDER BY p.product_id FOR UPDATE OF p
                """);
             var update = c.prepareStatement("""
                UPDATE products SET is_active=?, archived_at=?, archive_reason=?, archived_by_user_id=NULL
                WHERE product_id=? AND NOT EXISTS (
                    SELECT 1 FROM product_lifecycle_audit a WHERE a.product_id=products.product_id
                      AND a.location_id=? AND (a.created_at,a.location_id) >= (?,?))
                """)) {
            candidates.setString(1,remote.toString());
            int changed = 0;
            try (var rows = candidates.executeQuery()) {
                while (rows.next()) {
                    int id = rows.getInt(1);
                    boolean archive = "ARCHIVE".equals(rows.getString(2));
                    Timestamp time = rows.getTimestamp(3);
                    if (archive && hasStock(c,id)) {
                        System.err.println("Archive pending for product "+id+" with nonzero stock.");
                        continue;
                    }
                    update.setBoolean(1,!archive);
                    update.setTimestamp(2,archive ? time : null);
                    update.setString(3,archive ? rows.getString(4) : null);
                    update.setInt(4,id);
                    update.setInt(5,local);
                    update.setTimestamp(6,time);
                    update.setInt(7,rows.getInt(5));
                    if (update.executeUpdate() == 1) {
                        StorefrontAdminService.unpublishArchivedProduct(c,id);
                        changed++;
                    }
                }
            }
            return changed;
        }
    }

    private static boolean hasStock(Connection c,int product) throws SQLException {
        try (var p = c.prepareStatement("SELECT quantity_on_hand FROM inventory WHERE product_id=? FOR UPDATE")) {
            p.setInt(1,product);
            try (var r = p.executeQuery()) {
                while (r.next()) if (r.getInt(1) != 0) return true;
                return false;
            }
        }
    }
}
