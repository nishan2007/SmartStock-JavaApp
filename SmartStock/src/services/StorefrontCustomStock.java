package services;

import com.google.gson.JsonObject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

final class StorefrontCustomStock {
    private StorefrontCustomStock() {}

    static void attach(Connection c, JsonObject snapshot, int location) throws SQLException {
        var items = new ArrayList<>(ServiceProductPhotos.items(snapshot));
        for (var shirt : snapshot.getAsJsonArray("shirts")) items.add(shirt.getAsJsonObject());
        if (items.isEmpty()) return;

        var ids = items.stream().map(item -> item.get("id").getAsLong()).distinct().toArray(Long[]::new);
        Map<Long, Map<Long, Boolean>> stock = new HashMap<>();
        var itemIds = c.createArrayOf("bigint", ids);
        try {
            for (var row : StorefrontService.rows(c, """
                SELECT i.custom_item_id AS item, COALESCE(v.custom_variant_id,0) AS variant,
                    CASE WHEN i.has_variants AND v.custom_variant_id IS NULL THEN true
                         ELSE custom_stock_value(i.custom_item_id,v.custom_variant_id,?,'quantity_on_hand')<=0
                    END AS "outOfStock"
                FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v
                    ON i.has_variants AND v.custom_item_id=i.custom_item_id AND v.is_active
                WHERE i.custom_item_id=ANY(?) AND i.product_type='INVENTORY'
                """, location, itemIds)) {
                var entry = row.getAsJsonObject();
                stock.computeIfAbsent(entry.get("item").getAsLong(), id -> new HashMap<>())
                    .put(entry.get("variant").getAsLong(), entry.get("outOfStock").getAsBoolean());
            }
        } finally {
            itemIds.free();
        }

        for (var item : items) {
            var balances = stock.get(item.get("id").getAsLong());
            if (balances == null) continue;
            var variants = item.getAsJsonArray("variants");
            boolean allOutOfStock = true;
            for (var value : variants) {
                var variant = value.getAsJsonObject();
                boolean outOfStock = Boolean.TRUE.equals(balances.get(variant.get("id").getAsLong()));
                variant.addProperty("outOfStock", outOfStock);
                allOutOfStock &= outOfStock;
            }
            item.addProperty("outOfStock", variants.isEmpty() ? Boolean.TRUE.equals(balances.get(0L)) : allOutOfStock);
        }
    }
}
