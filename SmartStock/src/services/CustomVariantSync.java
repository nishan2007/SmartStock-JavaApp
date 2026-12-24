package services;

import com.google.gson.JsonObject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import static services.CrossStoreProductSyncService.*;
import static services.CustomCatalogSync.flag;

/** Reconcile each option independently so one disputed label cannot block other sizes. */
final class CustomVariantSync {
    private CustomVariantSync() {}

    record Result(boolean changed, SQLException pending) {}

    static Result refresh(Connection c, int location, int origin, CatalogSource source,
                           JsonObject item, List<JsonObject> before) throws SQLException {
        if (!flag(item,"has_variants")) return new Result(false,null);
        if (!c.getAutoCommit() || location == origin || !flag(before.get(0),"has_variants"))
            throw new SQLException("Invalid custom variant sync context.");
        boolean changed = false;
        SQLException pending = null;
        for (var remote : source.rows("custom_order_item_variants")) {
            if (!Objects.equals(text(remote,"custom_item_id"),text(item,"custom_item_id"))
                    || !flag(remote,"is_active")) continue;
            if (before.isEmpty() || !flag(before.get(0),"is_active") || flag(before.get(0),"is_archived")
                    || !flag(before.get(0),"has_variants") || !CustomCatalogPhotos.same(before.get(0),item,false))
                throw new SQLException("Custom parent changed during sync. Retry.");
            try {
                var match = match(before,remote);
                // Full snapshots already went through three-way reconciliation. A blank
                // local size can now represent an intentional edit waiting to be sent.
                if (match!=null && item.has("additional_image_urls")) continue;
                if (match != null && !needsSize(match,remote)) continue;
                var plan = match == null ? CustomCatalogSync.plan(source,item,List.of(remote)) : null;
                c.setAutoCommit(false);
                try {
                    try (var s = c.createStatement()) { s.execute("SELECT pg_advisory_xact_lock(728493,0)"); }
                    if (!before.equals(CustomCatalogPhotos.read(c,text(item,"sku"),true)))
                        throw new SQLException("Custom item edited during sync. Retry.");
                    if (match == null) {
                        CustomCatalogSync.insert(c,location,origin,plan,before.get(0).get("custom_item_id").getAsLong());
                        CustomCatalogEdits.merge(c,origin,source,item);
                    } else {
                        try (var p = c.prepareStatement("""
                                UPDATE custom_order_item_variants SET size=?, updated_at=now()
                                WHERE custom_variant_id=? AND nullif(trim(size),'') IS NULL
                                """)) {
                            p.setString(1,text(remote,"size"));
                            p.setLong(2,match.get("custom_variant_id").getAsLong());
                            if (p.executeUpdate()!=1) throw new SQLException("Custom size changed. Retry.");
                        }
                    }
                    // The legacy totals trigger also runs on metadata-only updates.
                    var after = CustomCatalogPhotos.read(c,text(item,"sku"),false);
                    for (String field : List.of("quantity_on_hand","sold_quantity","reorder_level")) {
                        if (after.isEmpty() || !Objects.equals(before.get(0).get(field),after.get(0).get(field)))
                            throw new SQLException("Variant sync would change local totals. Review required.");
                    }
                    c.commit();
                    changed = true;
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            } catch (SQLException e) {
                if (c.isClosed() || !c.getAutoCommit()) throw e;
                pending = e;
                continue;
            }
            before = CustomCatalogPhotos.read(c,text(item,"sku"),false);
        }
        return new Result(changed,pending);
    }

    private static JsonObject match(List<JsonObject> rows, JsonObject remote) throws SQLException {
        boolean conflict = false;
        var created = timestamp(remote,"created_at");
        for (var local : rows.subList(1,rows.size())) {
            if (CustomCatalogPhotos.same(local,remote,true)) return local;
            if (remote.has("additional_image_urls") && CustomCatalogEdits.identity(local,remote)) return local;
            if (Objects.toString(text(local,"sku"),"").equalsIgnoreCase(text(remote,"sku"))
                    || timestamp(local,"created_at").equals(created)
                    || CustomCatalogPhotos.sameOptions(local,remote)) conflict = true;
        }
        if (conflict) throw new SQLException("Custom variant identity needs review: "+text(remote,"sku"));
        return null;
    }

    // Only fill a blank on a verified barcode match. Never replace a local size or reactivate a row.
    private static boolean needsSize(JsonObject local, JsonObject remote) {
        return flag(local,"is_active") && !Objects.toString(text(local,"barcode"),"").isBlank()
                && Objects.equals(text(local,"variant_name"),text(remote,"variant_name"))
                && Objects.equals(text(local,"color"),text(remote,"color"))
                && Objects.toString(text(local,"size"),"").isBlank()
                && !Objects.toString(text(remote,"size"),"").isBlank();
    }
}
