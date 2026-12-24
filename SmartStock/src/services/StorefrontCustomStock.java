package services;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class StorefrontCustomStock {
    private StorefrontCustomStock() {}

    // IDs are local to a database. A shared identifier requires the same SKU and
    // physical attributes. Variant identifiers are scoped to the parent item.
    static String key(String parent, String sku, String name, String size, String color) {
        if (parent == null || sku == null || sku.isBlank() || name == null || name.isBlank()) return null;
        String value = String.join("\0", parent, sku.strip(), name.strip(),
                size == null ? "" : size.strip().replaceAll("(?i)(\\d)\\s+oz\\b", "$1oz"),
                color == null ? "" : color.strip());
        return UUID.nameUUIDFromBytes(value.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)).toString();
    }

    static String itemKey(JsonObject row) {
        return key("", StorefrontService.text(row, "sku"), StorefrontService.text(row, "item_name"),
                StorefrontService.text(row, "size"), StorefrontService.text(row, "color"));
    }

    static String variantKey(String parent, JsonObject row) {
        return key(parent, StorefrontService.text(row, "variant_sku"), StorefrontService.text(row, "variant_name"),
                StorefrontService.text(row, "variant_size"), StorefrontService.text(row, "variant_color"));
    }

    static final String IDENTITY_COLUMNS = """
            i.sku,i.item_name,i.size,i.color,v.sku AS variant_sku,v.variant_name,
            v.size AS variant_size,v.color AS variant_color
            """;

    static void attach(Connection c, JsonObject snapshot, int location) throws SQLException {
        var items = new ArrayList<>(ServiceProductPhotos.items(snapshot));
        for (var shirt : snapshot.getAsJsonArray("shirts")) items.add(shirt.getAsJsonObject());
        if (items.isEmpty()) return;

        var ids = items.stream().map(item -> item.get("id").getAsLong()).distinct().toArray(Long[]::new);
        Map<Long, Map<Long, Boolean>> stock = new HashMap<>();
        Map<Long, String> itemKeys = new HashMap<>();
        Map<Long, String> variantKeys = new HashMap<>();
        var itemIds = c.createArrayOf("bigint", ids);
        try {
            for (var row : StorefrontService.rows(c, """
                SELECT __IDENTITY__,i.custom_item_id AS item, COALESCE(v.custom_variant_id,0) AS variant,
                    CASE WHEN i.has_variants AND v.custom_variant_id IS NULL THEN true
                         ELSE custom_stock_value(i.custom_item_id,v.custom_variant_id,?,'quantity_on_hand')<=0
                    END AS "outOfStock"
                FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v
                    ON i.has_variants AND v.custom_item_id=i.custom_item_id AND v.is_active
                WHERE i.custom_item_id=ANY(?) AND i.product_type='INVENTORY'
                """.replace("__IDENTITY__", IDENTITY_COLUMNS), location, itemIds)) {
                var entry = row.getAsJsonObject();
                long item = entry.get("item").getAsLong(), variant = entry.get("variant").getAsLong();
                stock.computeIfAbsent(item, id -> new HashMap<>()).put(variant, entry.get("outOfStock").getAsBoolean());
                String key = itemKey(entry);
                itemKeys.put(item, key);
                if (variant != 0) variantKeys.put(variant, variantKey(key, entry));
            }
        } finally {
            itemIds.free();
        }

        for (var item : items) {
            long id = item.get("id").getAsLong();
            var balances = stock.get(id);
            if (balances == null) continue;
            String key = itemKeys.get(id);
            if (key != null) item.addProperty("stockKey", key);
            var variants = item.getAsJsonArray("variants");
            if (variants.isEmpty()) {
                if (balances.containsKey(0L)) item.addProperty("outOfStock", balances.get(0L));
                continue;
            }
            boolean allOutOfStock = true, complete = true;
            for (var value : variants) {
                var variant = value.getAsJsonObject();
                long option = variant.get("id").getAsLong();
                String optionKey = option == 0 ? key : variantKeys.get(option);
                if (optionKey != null) variant.addProperty("stockKey", optionKey);
                // A variant can be retired between the listing and stock reads.
                // An unmatched option gives no evidence for either stock label.
                Boolean outOfStock = balances.get(option);
                if (outOfStock == null) {
                    complete = false;
                    continue;
                }
                variant.addProperty("outOfStock", outOfStock);
                allOutOfStock &= outOfStock;
            }
            if (complete || !allOutOfStock) item.addProperty("outOfStock", allOutOfStock);
        }
    }
}
