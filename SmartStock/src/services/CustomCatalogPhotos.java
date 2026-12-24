package services;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static services.CrossStoreProductSyncService.*;
import static services.CustomCatalogSync.flag;

/** Import additional photos and missing sizes only after matching the parent and variant. */
final class CustomCatalogPhotos {
    private CustomCatalogPhotos() {}
    private static final String ITEM="custom_item_id", VARIANT="custom_variant_id";
    private record Change(JsonObject local,JsonObject incoming,List<JsonObject> assets) {}

    static boolean same(JsonObject local,JsonObject remote,boolean variant) throws SQLException {
        if (text(remote,"created_at")==null || text(remote,"sku")==null ||
                !text(remote,"sku").equalsIgnoreCase(text(local,"sku")) ||
                !timestamp(local,"created_at").equals(timestamp(remote,"created_at"))) return false;
        String code=Objects.toString(text(local,"barcode"),"").trim();
        if (!code.equals(Objects.toString(text(remote,"barcode"),"").trim())) return false;
        if (variant && code.isEmpty()) {
            for (String field:List.of("size","color","variant_name"))
                if (!Objects.toString(text(local,field),"").trim().equalsIgnoreCase(
                        Objects.toString(text(remote,field),"").trim())) return false;
        }
        return true;
    }

    static List<JsonObject> read(Connection c,String sku,boolean lock) throws SQLException {
        var result=new ArrayList<JsonObject>();
        try (var p=c.prepareStatement("SELECT to_jsonb(i)::text FROM custom_order_items i WHERE upper(sku)=upper(?)"
                +(lock?" FOR UPDATE":""))) {
            p.setString(1,sku);
            try (var r=p.executeQuery()) {
                if (!r.next()) return result;
                result.add(JsonParser.parseString(r.getString(1)).getAsJsonObject());
            }
        }
        if (flag(result.get(0),"has_variants")) {
            try(var p=c.prepareStatement("SELECT to_jsonb(v)::text FROM custom_order_item_variants v WHERE custom_item_id=? ORDER BY custom_variant_id"
                    +(lock?" FOR UPDATE":""))) {
                p.setLong(1,result.get(0).get(ITEM).getAsLong());
                try(var r=p.executeQuery()) {
                    while(r.next()) result.add(JsonParser.parseString(r.getString(1)).getAsJsonObject());
                }
            }
        }
        return result;
    }

    static boolean refresh(Connection c,int location,int origin,CatalogSource source,JsonObject item) throws SQLException {
        if (text(item,"created_at")==null) return false;
        String sku=text(item,"sku");
        var before=read(c,sku,false);
        if (before.isEmpty()) return false;
        var parent=before.get(0);
        boolean edited=CustomCatalogEdits.refresh(c,origin,source,item);
        if (edited) {
            before=read(c,sku,false);
            parent=before.get(0);
        }
        if (!flag(parent,"is_active") || flag(parent,"is_archived")
                || !flag(item,"is_active") || flag(item,"is_archived")) return edited;
        if (!same(parent,item,false)) throw new SQLException("Custom parent identity needs review.");
        var variants=CustomVariantSync.refresh(c,location,origin,source,item,before);
        if (variants.changed()) {
            before=read(c,sku,false);
            // A variant write can update the parent's timestamp through a database trigger.
            if (before.isEmpty() || !parent.get(ITEM).equals(before.get(0).get(ITEM))
                    || !same(before.get(0),item,false) || !flag(before.get(0),"is_active")
                    || flag(before.get(0),"is_archived"))
                throw new SQLException("Custom parent edited during sync. Retry.");
            parent=before.get(0);
        }
        if (item.has("additional_image_urls")) {
            if (variants.pending()!=null) throw variants.pending();
            return edited || variants.changed();
        }
        var changes=new ArrayList<Change>();
        prepare(c,source,parent,item,changes);

        if (flag(parent,"has_variants") && flag(item,"has_variants")) {
            for (var remote:source.rows("custom_order_item_variants")) {
                if (!Objects.equals(text(remote,ITEM),text(item,ITEM)) || !flag(remote,"is_active")) continue;
                JsonObject found=null;
                for (var local:before.subList(1,before.size())) {
                    if (same(local,remote,true)) { found=local; break; }
                }
                if (found!=null && flag(found,"is_active")) prepare(c,source,found,remote,changes);
            }
        }
        if (changes.isEmpty()) {
            if (variants.pending()!=null) throw variants.pending();
            return variants.changed();
        }
        c.setAutoCommit(false);
        try {
            try(var s=c.createStatement()){s.execute("SELECT pg_advisory_xact_lock(728493,0)");}
            if (!before.equals(read(c,sku,true))) throw new SQLException("Item edited during photo sync. Retry.");
            for (var change:changes) apply(c,change);

            c.commit();
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            throw e;
        } finally { c.setAutoCommit(true); }
        if (variants.pending()!=null) throw variants.pending();
        return true;
    }

    static boolean sameOptions(JsonObject local,JsonObject incoming) {
        for (String key:List.of("variant_name","color","size"))
            if (!Objects.toString(text(local,key),"").trim().equalsIgnoreCase(
                    Objects.toString(text(incoming,key),"").trim())) return false;
        return true;
    }

    static Set<String> refs(JsonObject row) {
        Set<String> refs=new LinkedHashSet<>();
        String main=text(row,"image_url");
        if (main!=null && !main.isBlank()) refs.add(main);
        var gallery=row.get("additional_image_urls");
        if (gallery!=null && !gallery.isJsonNull()) {
            var values=gallery.isJsonArray()?gallery.getAsJsonArray():JsonParser.parseString(gallery.getAsString()).getAsJsonArray();
            for (var value:values) refs.add(value.getAsString());
        }
        return refs;
    }

    // A strict superset cannot bounce back on the next sync. Never drop local artwork.
    static boolean expands(Set<String> local,Set<String> incoming) {
        return incoming.size()>local.size() && incoming.containsAll(local);
    }

    private static void prepare(Connection c,CatalogSource source,JsonObject local,JsonObject remote,
                                List<Change> changes) throws SQLException {
        var current=refs(local);
        var proposed=refs(remote);
        if (proposed.size()<=current.size() || !ImageAssetReference.isAssetReference(text(remote,"image_url"))) return;
        for (var value:proposed) if (!ImageAssetReference.isAssetReference(value)) return;
        var assets=new ArrayList<JsonObject>();
        collectAssets(source,remote,Set.of("CUSTOM_ITEM","CUSTOM_VARIANT"),assets);
        Set<String> hashes=new HashSet<>(), previous=new HashSet<>();
        for (var asset:assets) {
            String hash=text(asset,"sha256");
            if (!"PUBLIC".equals(text(asset,"access_level")) || !"ACTIVE".equals(text(asset,"lifecycle_status"))
                    || !"PRESENT".equals(text(asset,"cloud_status")) || hash==null || !hash.matches("(?i)[a-f0-9]{64}"))
                throw new SQLException("Custom photo is awaiting a verified public source.");
            hashes.add(hash.toLowerCase(Locale.ROOT));
        }
        for (var value:current) {
            if (!ImageAssetReference.isAssetReference(value)) return;
            try(var p=c.prepareStatement("SELECT lower(sha256) FROM image_assets WHERE asset_id=? AND access_level='PUBLIC'")) {
                p.setObject(1,ImageAssetReference.assetId(value));
                try(var r=p.executeQuery()){if (!r.next()) return; previous.add(r.getString(1));}
            }
        }
        if (expands(previous,hashes)) changes.add(new Change(local,remote,assets));
    }

    private static void apply(Connection c,Change change) throws SQLException {
        for (var asset:change.assets()) ensureAsset(c,asset);
        var row=ProductImageIdentity.photos(c,change.incoming());
        boolean variant=change.local().has(VARIANT);
        String table=variant?"custom_order_item_variants":"custom_order_items";
        String key=variant?VARIANT:ITEM;
        try(var p=c.prepareStatement("UPDATE "+table+" SET image_url=?,additional_image_urls=?::jsonb,updated_at=now() WHERE "+key+"=?")) {
            p.setString(1,text(row,"image_url"));
            p.setString(2,row.has("additional_image_urls")&&!row.get("additional_image_urls").isJsonNull()?
                    row.get("additional_image_urls").toString():"[]");
            p.setLong(3,change.local().get(key).getAsLong());
            if(p.executeUpdate()!=1) throw new SQLException("Missing custom photo owner.");
        }
    }
}
