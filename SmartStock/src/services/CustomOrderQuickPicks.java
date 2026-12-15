package services;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** Store-owned Quick Pick definitions and price snapshots. */
public final class CustomOrderQuickPicks {
    private static final com.google.gson.Gson JSON = LanJson.create();

    private CustomOrderQuickPicks() {}

    public record Component(int productId, int quantity, String name, String sku) {
        public Component(int productId, int quantity) {
            this(productId,quantity,null,null);
        }
        public String label() {
            return name == null ? "Inventory item #" + productId
                    : name + (sku == null || sku.isBlank() ? "" : " (" + sku + ")");
        }
    }
    public record Definition(Long id, String name, boolean active, List<Component> components,
                             List<Long> printPresetIds) {}
    public record Part(int productId, String name, String sku, int quantity, BigDecimal price) {
        public String label() {
            return quantity + " \u00d7 " + name + (sku == null || sku.isBlank() ? "" : " (" + sku + ")");
        }
    }
    public record Print(long materialId, String materialName, long presetId, String presetName, BigDecimal price) {
    }
    public record Quote(long id, String name, List<Part> parts, List<Print> prints, String version, int quantity) {
        public Quote(long id,String name,List<Part> parts,List<Print> prints,String version) {
            this(id,name,parts,prints,version,1);
        }
        public Quote withQuantity(int count) {
            if (count < 1 || (long)prints.size()*count > Integer.MAX_VALUE || parts.stream().anyMatch(p -> (long)p.quantity()*count > Integer.MAX_VALUE)
                    || total().multiply(BigDecimal.valueOf(count)).compareTo(new BigDecimal("9999999999")) > 0)
                throw new IllegalArgumentException("Enter a smaller Quick Pick quantity.");
            return new Quote(id,name,parts,prints,version,count);
        }
        public BigDecimal lineBase() {
            return base().multiply(BigDecimal.valueOf(quantity));
        }
        public BigDecimal linePrintCharge() {
            return printCharge().multiply(BigDecimal.valueOf(quantity));
        }
        public List<CustomOrderDataService.PrintAddonRequest> addons() {
            return prints.stream().map(p -> new CustomOrderDataService.PrintAddonRequest(p.materialId(),p.materialName(),
                    p.presetId(),p.presetName(),"FIXED_PRESET",null,quantity,p.price().multiply(BigDecimal.valueOf(quantity)))).toList();
        }
        public String lineSummary() {
            return (quantity == 1 ? "" : quantity + " sets. ") + "Per set: " + componentSummary();
        }
        public BigDecimal base() {
            return parts.stream().map(p -> p.price().multiply(BigDecimal.valueOf(p.quantity())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        public BigDecimal printCharge() {
            return prints.stream().map(Print::price).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        public BigDecimal total() {
            return base().add(printCharge());
        }
        public String componentSummary() {
            return String.join(", ", parts.stream().map(Part::label).toList());
        }
    }
    public record Option(long id, String name, Quote quote, String unavailable) {}

    public static List<Definition> definitions(Connection c, boolean activeOnly) throws SQLException {
        var result = new ArrayList<Definition>();
        String sql = "SELECT quick_pick_id,name,active,components,print_preset_ids FROM custom_order_quick_picks"
                + (activeOnly ? " WHERE active" : "") + " ORDER BY lower(name),quick_pick_id";
        try (var p = c.prepareStatement(sql); var rows = p.executeQuery()) {
            while (rows.next()) result.add(readDefinition(rows));
        }
        if (activeOnly || result.isEmpty()) return result;
        try (var p = c.prepareStatement("""
                SELECT p.product_id,p.name,p.sku FROM products p
                WHERE EXISTS (
                    SELECT 1 FROM custom_order_quick_picks q
                    CROSS JOIN LATERAL jsonb_array_elements(q.components) part
                    WHERE (part->>'productId')::int=p.product_id
                )
                """); var rows = p.executeQuery()) {
            var labels = new java.util.HashMap<Integer,Component>();
            while (rows.next()) {
                int id = rows.getInt(1);
                labels.put(id,new Component(id,0,rows.getString(2),rows.getString(3)));
            }
            return result.stream().map(d -> new Definition(d.id(),d.name(),d.active(),d.components().stream()
                    .map(part -> {
                        Component label = labels.get(part.productId());
                        return label == null ? part : new Component(part.productId(),part.quantity(),label.name(),label.sku());
                    }).toList(),d.printPresetIds())).toList();
        }
    }

    public static List<Option> options(Connection c) throws SQLException {
        var result = new ArrayList<Option>();
        for (Definition definition : definitions(c, true)) {
            try {
                result.add(new Option(definition.id(), definition.name(), quote(c, definition, false), null));
            } catch (Unavailable e) {
                result.add(new Option(definition.id(), definition.name(), null, e.getMessage()));
            }
        }
        return result;
    }

    public static long save(Connection c, Definition input) throws SQLException {
        if (input == null || input.name() == null || input.name().isBlank() || input.name().strip().length() > 200
                || input.components() == null || input.components().isEmpty()
                || input.printPresetIds() == null || input.printPresetIds().isEmpty()) {
            throw new IllegalArgumentException("Enter a name, at least one inventory part, and at least one print preset.");
        }
        var products = new HashSet<Integer>();
        for (Component part : input.components()) {
            if (part == null || part.productId() <= 0 || part.quantity() <= 0 || !products.add(part.productId()))
                throw new IllegalArgumentException("Enter a positive whole quantity for each distinct inventory item.");
        }
        var presets = new HashSet<Long>();
        for (Long id : input.printPresetIds()) {
            if (id == null || id <= 0 || !presets.add(id))
                throw new IllegalArgumentException("Select distinct fixed-price print presets.");
        }
        var definition = new Definition(input.id(), input.name().strip(), input.active(),
                input.components().stream().sorted(Comparator.comparingInt(Component::productId))
                        .map(p -> new Component(p.productId(),p.quantity())).toList(),
                List.copyOf(input.printPresetIds()));
        if (definition.id() != null) {
            try (var p = c.prepareStatement("SELECT 1 FROM custom_order_quick_picks WHERE quick_pick_id=? FOR UPDATE")) {
                p.setLong(1,definition.id());
                try (var rows = p.executeQuery()) {
                    if (!rows.next()) throw new IllegalArgumentException("This Quick Pick no longer exists.");
                }
            }
        }
        quote(c, definition, true);
        String sql = definition.id() == null
                ? "INSERT INTO custom_order_quick_picks(name,active,components,print_preset_ids) VALUES(?,?,?::jsonb,?::jsonb) RETURNING quick_pick_id"
                : "UPDATE custom_order_quick_picks SET name=?,active=?,components=?::jsonb,print_preset_ids=?::jsonb WHERE quick_pick_id=? RETURNING quick_pick_id";
        try (var p = c.prepareStatement(sql)) {
            p.setString(1, definition.name());
            p.setBoolean(2, definition.active());
            p.setString(3, JSON.toJson(definition.components()));
            p.setString(4, JSON.toJson(definition.printPresetIds()));
            if (definition.id() != null) p.setLong(5, definition.id());
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException("This Quick Pick no longer exists.");
                return r.getLong(1);
            }
        }
    }

    public static long deactivate(Connection c, long id) throws SQLException {
        try (var p = c.prepareStatement("UPDATE custom_order_quick_picks SET active=false WHERE quick_pick_id=?")) {
            p.setLong(1, id);
            if (p.executeUpdate() != 1) throw new IllegalArgumentException("This Quick Pick no longer exists.");
        }
        return id;
    }

    public static Quote verify(Connection c, Quote submitted) throws SQLException {
        try (var p = c.prepareStatement("""
                SELECT quick_pick_id,name,active,components,print_preset_ids
                FROM custom_order_quick_picks WHERE quick_pick_id=? AND active FOR SHARE
                """)) {
            p.setLong(1, submitted.id());
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new Unavailable("This Quick Pick is no longer active.");
                Quote latest = quote(c, readDefinition(r), true);
                if (!latest.version().equals(submitted.version()))
                    throw new Unavailable(latest.name() + " changed. Review the updated Quick Pick before saving.");
                return latest.withQuantity(submitted.quantity());
            }
        }
    }

    private static Definition readDefinition(ResultSet r) throws SQLException {
        return new Definition(r.getLong(1), r.getString(2), r.getBoolean(3),
                List.of(JSON.fromJson(r.getString(4), Component[].class)),
                List.of(JSON.fromJson(r.getString(5), Long[].class)));
    }

    private static Quote quote(Connection c, Definition definition, boolean lock) throws SQLException {
        var parts = new ArrayList<Part>();
        try (var p = c.prepareStatement("""
                SELECT name,sku,price,is_active,COALESCE(product_type,'INVENTORY')
                FROM products WHERE product_id=?
                """ + (lock ? " FOR SHARE" : ""))) {
            for (Component component : definition.components()) {
                p.setInt(1, component.productId());
                try (var r = p.executeQuery()) {
                    if (!r.next()) throw new Unavailable("Inventory item #" + component.productId() + " was removed.");
                    BigDecimal price = r.getBigDecimal(3);
                    if (!r.getBoolean(4) || !"INVENTORY".equals(r.getString(5)) || price == null || price.signum() < 0)
                        throw new Unavailable(r.getString(1) + " must be active inventory with a selling price.");
                    parts.add(new Part(component.productId(), r.getString(1), r.getString(2), component.quantity(), price));
                }
            }
        }
        var prints = new ArrayList<Print>();
        try (var p = c.prepareStatement("""
                SELECT m.print_material_id,m.material_name,s.preset_name,s.fixed_price,
                       m.is_active AND s.is_active,COALESCE(s.pricing_mode,'FIXED_PRESET')
                FROM custom_order_print_size_presets s
                JOIN custom_order_print_materials m ON m.print_material_id=s.print_material_id
                WHERE s.print_size_preset_id=?
                """ + (lock ? " FOR SHARE OF s,m" : ""))) {
            for (long id : definition.printPresetIds()) {
                p.setLong(1, id);
                try (var r = p.executeQuery()) {
                    if (!r.next()) throw new Unavailable("Print preset #" + id + " was removed.");
                    BigDecimal price = r.getBigDecimal(4);
                    if (!r.getBoolean(5) || !"FIXED_PRESET".equals(r.getString(6)) || price == null || price.signum() < 0)
                        throw new Unavailable(r.getString(3) + " must be an active fixed-price print preset.");
                    prints.add(new Print(r.getLong(1), r.getString(2), id, r.getString(3), price));
                }
            }
        }
        long id = definition.id() == null ? 0 : definition.id();
        var content = new Quote(id, definition.name(), parts, prints, null);
        return new Quote(id, content.name(), List.copyOf(parts), List.copyOf(prints), LanSecurity.sha256(JSON.toJson(content)));
    }

    static ServerCustomOrderDataService.OrderLineRequest validate(Connection c,
            ServerCustomOrderDataService.OrderLineRequest line) throws SQLException {
        if (line == null || line.quickPick() == null) return line;
        if (line.customItemId() != null || line.customVariantId() != null || line.inventoryProductId() != null
                || line.customerItem() != null || !"FIXED".equals(line.pricingType())
                || line.priceOverridePrice() != null || (line.priceOverrideReason() != null && !line.priceOverrideReason().isBlank()))
            throw new IllegalArgumentException("A Quick Pick uses its configured parts and prices.");
        Quote quote = verify(c, line.quickPick());
        var json = JSON.toJsonTree(line).getAsJsonObject();
        json.addProperty("itemName", quote.name());
        json.addProperty("customizationDetails", quote.lineSummary());
        json.addProperty("baseItemPrice", quote.lineBase());
        json.addProperty("areaPrice", quote.lineBase());
        json.addProperty("originalBasePrice", quote.lineBase());
        json.addProperty("originalLineTotal", quote.lineBase().add(quote.linePrintCharge()));
        json.addProperty("printCharge", quote.linePrintCharge());
        json.addProperty("printLineCount", Math.multiplyExact(quote.prints().size(),quote.quantity()));
        json.add("printAddons", JSON.toJsonTree(quote.addons()));
        json.add("quickPick", JSON.toJsonTree(quote));
        return JSON.fromJson(json, ServerCustomOrderDataService.OrderLineRequest.class);
    }

    public static final class Unavailable extends SQLException {
        Unavailable(String message) {
            super(message, "22023");
        }
    }
}
