package services;

import com.google.gson.*;
import data.EnvironmentProfile;
import java.sql.*;
import java.util.*;
import static services.CrossStoreProductSyncService.*;

/** Pull verified custom catalogue changes without importing another store's stock. */
final class CustomCatalogSync {
    private static final String ITEMS = "custom_order_items", VARIANTS = "custom_order_item_variants";
    private static final String ITEM = "custom_item_id", VARIANT = "custom_variant_id";
    private static final Set<String> PHOTOS = Set.of("CUSTOM_ITEM","CUSTOM_VARIANT");

    private CustomCatalogSync() {}

    static String refresh(Connection c, int location) throws SQLException {
        if (EnvironmentProfile.active() != EnvironmentProfile.PRODUCTION) return "";
        Integer origin = sourceLocation(c,location);
        if (origin == null) return "";
        return reconcile(c,location,origin,verifiedSource().load(origin));
    }

    static Integer sourceLocation(Connection c,int location) throws SQLException {
        try (var p = c.prepareStatement("""
                SELECT s.location_id FROM locations d JOIN locations s
                  ON lower(s.name) = CASE lower(d.name)
                      WHEN 'rosehall' THEN 'skeldon'
                      WHEN 'skeldon' THEN 'rosehall'
                  END
                WHERE d.location_id=? AND s.location_id<>d.location_id
                """)) {
            p.setInt(1,location);
            try (var r = p.executeQuery()) {
                if (!r.next()) return null;
                int origin = r.getInt(1);
                if (r.next()) throw new SQLException("Ambiguous custom catalogue source.");
                return origin;
            }
        }
    }

    static String reconcile(Connection c,int location,int origin,CatalogSource source) throws SQLException {
        if (!c.getAutoCommit() || location == origin) throw new SQLException("Invalid custom catalogue context.");
        int added = 0, pending = 0, refreshed = 0;
        for (JsonObject item : source.rows(ITEMS)) {
            try {
                if (exists(c,item)) {
                    if (CustomCatalogPhotos.refresh(c,location,origin,source,item)) refreshed++;
                    continue;
                }
                if (!flag(item,"is_active") || flag(item,"is_archived")) continue;
                Plan plan = plan(source,item);
                c.setAutoCommit(false);
                try {
                    try (var s = c.createStatement()) { s.execute("SELECT pg_advisory_xact_lock(728493,0)"); }
                    boolean missing = !exists(c,item);
                    if (missing) {
                        insert(c,location,origin,plan);
                        CustomCatalogEdits.merge(c,origin,source,item);
                    }
                    c.commit();
                    if (missing) added++;
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            } catch (SQLException | RuntimeException e) {
                if (c.isClosed() || !c.getAutoCommit()) throw e;
                pending++;
                System.err.println("Custom catalogue item " + text(item,ITEM) + " pending: " + e.getMessage());
            }
        }
        return added + pending + refreshed == 0 ? "" : "; custom items added=" + added + ", pending=" + pending
                + (refreshed==0 ? "" : ", existing items refreshed=" + refreshed);
    }

    // CloudRowMirrorService reads PostgreSQL booleans through ResultSet.getString().
    static boolean flag(JsonObject row,String field) {
        String value = text(row,field);
        return "t".equalsIgnoreCase(value) || Boolean.parseBoolean(value);
    }

    private static boolean exists(Connection c, JsonObject item) throws SQLException {
        String sku = text(item,"sku"), name = text(item,"item_name");
        if (sku == null || sku.isBlank() || name == null || name.isBlank())
            throw new SQLException("Missing permanent SKU or item name.");
        try (var p = c.prepareStatement("""
                SELECT sku,item_name,to_jsonb(custom_order_items)::text FROM custom_order_items
                WHERE upper(sku)=upper(?) OR lower(trim(item_name))=lower(trim(?))
                """)) {
            p.setString(1,sku);
            p.setString(2,name);
            try (var r = p.executeQuery()) {
                boolean conflict = false;
                while (r.next()) {
                    if (sku.equalsIgnoreCase(r.getString(1)) && (name.equalsIgnoreCase(r.getString(2))
                            || (item.has("additional_image_urls") && CustomCatalogEdits.identity(
                            JsonParser.parseString(r.getString(3)).getAsJsonObject(),item)))) return true;
                    conflict = true;
                }
                if (!conflict) return false;
                throw new SQLException("Local custom item name or SKU conflict.");
            }
        }
    }

    record Entry(JsonObject row,List<String> extras) {}
    record Plan(List<Entry> entries,List<Map.Entry<String,JsonObject>> references,List<JsonObject> assets) {}

    static Plan plan(CatalogSource source,JsonObject item) throws SQLException {
        return plan(source,item,null);
    }

    static Plan plan(CatalogSource source,JsonObject item,List<JsonObject> newVariants) throws SQLException {
        var refs = new LinkedHashMap<String,JsonObject>();
        var assets = new ArrayList<JsonObject>();
        var entries = new ArrayList<Entry>();
        List<JsonObject> rows = new ArrayList<>();
        if (newVariants != null) rows.addAll(newVariants);
        else {
            addReference(source,refs,item,"categories","category_id");
            var type = addReference(source,refs,item,"item_types","item_type_id");
            if (type != null) addReference(source,refs,type,"categories","category_id");
            rows.add(item);
            String parent = text(item,ITEM);
            if (parent == null) throw new SQLException("Missing source item ID.");
            for (var v : source.rows(VARIANTS)) if (parent.equals(text(v,ITEM))) rows.add(v);
            if (flag(item,"has_variants") && rows.size()==1)
                throw new SQLException("Waiting for item variants.");
        }
        for (var row : rows) {
            boolean variant = row != item;
            String key = variant ? VARIANT : ITEM;
            String id = text(row,key);
            if (id == null || Objects.toString(text(row,"sku"),"").isBlank())
                throw new SQLException("Incomplete custom catalogue identity.");
            addReference(source,refs,row,"item_brands","brand_id");
            collectAssets(source,row,PHOTOS,assets);
            var extras = new ArrayList<String>();
            for (var code : source.rows(variant ? "custom_order_item_variant_barcodes" : "custom_order_item_barcodes"))
                if (id.equals(text(code,key))) extras.add(text(code,"barcode"));
            var copy = row.deepCopy();
            for (String field : List.of(ITEM,VARIANT,"quantity_on_hand","sold_quantity","reorder_level"))
                copy.remove(field);
            entries.add(new Entry(copy,extras));
        }
        var ordered = new ArrayList<>(refs.entrySet());
        ordered.sort(Comparator.comparing(e -> !e.getKey().startsWith("categories:")));
        return new Plan(entries,ordered,assets);
    }

    private static void insert(Connection c,int location,int origin,Plan plan) throws SQLException {
        insert(c,location,origin,plan,null);
    }

    static void insert(Connection c,int location,int origin,Plan plan,Long parent) throws SQLException {
        List<String> codes = new ArrayList<>();
        for (var entry : plan.entries()) {
            codes.add(text(entry.row(),"barcode"));
            codes.addAll(entry.extras());
        }
        CatalogBarcodeService.requireAvailable(c,codes,null,null,null);
        var mapping = resolveReferences(c,plan.references(),origin,false);
        for (var asset : plan.assets()) ensureAsset(c,asset);
        for (var entry : plan.entries()) {
            boolean variant = parent != null;
            var row = ProductImageIdentity.photos(c,entry.row());
            remapReferences(row,mapping);
            if (variant) row.addProperty(ITEM,parent);
            String key = variant ? VARIANT : ITEM;
            long id = append(c,variant ? VARIANTS : ITEMS,key,row);
            if (!variant) parent = id;
            CustomItemStockService.ensure(c,parent,variant ? id : null,location);
            String table = variant ? "custom_order_item_variant_barcodes" : "custom_order_item_barcodes";
            try (var p = c.prepareStatement("INSERT INTO "+table+"("+key+",barcode) VALUES(?,?)")) {
                for (String barcode : entry.extras()) {
                    p.setLong(1,id);
                    p.setString(2,barcode);
                    p.executeUpdate();
                }
            }
        }
    }

    // Only local schema columns are SQL identifiers. Omitted IDs and stock use local defaults.
    private static long append(Connection c,String table,String key,JsonObject row) throws SQLException {
        var columns = new StringJoiner(",");
        var json = new HashSet<String>();
        try (var p = c.prepareStatement("""
                SELECT attname,atttypid::regtype::text FROM pg_attribute
                WHERE attrelid=?::regclass AND attnum>0 AND NOT attisdropped AND attgenerated=''
                """)) {
            p.setString(1,table);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    String name = r.getString(1);
                    if (!row.has(name)) continue;
                    columns.add("\"" + name.replace("\"","\"\"") + "\"");
                    if (Set.of("json","jsonb").contains(r.getString(2))) json.add(name);
                }
            }
        }
        JsonArray rows = new JsonArray();
        rows.add(row);
        var decoded = StoreCatalogRecoveryService.decodeJsonColumns(rows,json).get(0);
        try (var p = c.prepareStatement("INSERT INTO "+table+"("+columns+") SELECT "+columns+
                " FROM jsonb_populate_record(NULL::"+table+",?::jsonb) RETURNING "+key)) {
            p.setString(1,decoded.toString());
            try (var r = p.executeQuery()) { r.next(); return r.getLong(1); }
        }
    }
}
