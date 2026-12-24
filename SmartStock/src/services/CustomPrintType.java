package services;

import com.google.gson.JsonObject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/** Stable production method codes. They do not control storefront visibility or designer eligibility. */
public enum CustomPrintType {
    HTV("Heat Transfer Vinyl (HTV)"),
    ADHESIVE_VINYL("Adhesive Vinyl"),
    EMBROIDERY("Embroidery"),
    TRANSFER_PAPER("Transfer Paper"),
    SCREEN_PRINTING("Screen Printing"),
    DTF("DTF Printing"),
    SUBLIMATION("Sublimation"),
    UV("UV Printing"),
    LASER("Laser Engraving"),
    LARGE_FORMAT("Large Format Printing"),
    DOCUMENT("Document Printing"),
    PHOTO("Photo Printing & Framing"),
    PRINT_CUT("Print & Cut"),
    THREE_D("3D Printing"),
    FINISHING("Binding & Finishing");

    private final String label;
    CustomPrintType(String label) { this.label = label; }
    @Override public String toString() { return label; }

    public static Set<CustomPrintType> read(JsonObject item) {
        var selected = EnumSet.noneOf(CustomPrintType.class);
        if (!item.has("printTypes") || !item.get("printTypes").isJsonArray())
            throw new IllegalArgumentException("Choose valid print types.");
        for (var value : item.getAsJsonArray("printTypes")) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("Invalid print type.");
            try {
                if (!selected.add(valueOf(value.getAsString())))
                    throw new IllegalArgumentException();
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Unknown or repeated print type.");
            }
        }
        return selected;
    }

    static Map<Long,List<CustomPrintType>> load(Connection c) throws SQLException {
        var result = new LinkedHashMap<Long,List<CustomPrintType>>();
        try (var p = c.prepareStatement("SELECT custom_item_id, print_type FROM storefront.custom_item_print_types ORDER BY custom_item_id, print_type");
             var rows = p.executeQuery()) {
            while (rows.next()) result.computeIfAbsent(rows.getLong(1), k -> new ArrayList<>())
                    .add(valueOf(rows.getString(2)));
        }
        return result;
    }

    // The caller owns the LAN mutation transaction. Serialize replacements even for an empty selection.
    static void replace(Connection c, long id, Set<CustomPrintType> types) throws SQLException {
        try (var lock = c.prepareStatement("SELECT 1 FROM custom_order_items WHERE custom_item_id=? AND NOT is_archived FOR UPDATE")) {
            lock.setLong(1, id);
            try (var row = lock.executeQuery()) {
                if (!row.next()) throw new IllegalArgumentException("Choose a current custom item.");
            }
        }
        try (var delete = c.prepareStatement("DELETE FROM storefront.custom_item_print_types WHERE custom_item_id=?")) {
            delete.setLong(1, id);
            delete.executeUpdate();
        }
        try (var insert = c.prepareStatement("INSERT INTO storefront.custom_item_print_types(custom_item_id,print_type) VALUES (?,?)")) {
            for (var type : types) {
                insert.setLong(1, id);
                insert.setString(2, type.name());
                insert.addBatch();
            }
            if (!types.isEmpty()) insert.executeBatch();
        }
    }
}
