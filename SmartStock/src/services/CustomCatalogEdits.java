package services;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static services.CrossStoreProductSyncService.*;
import static services.CustomCatalogSync.flag;

/** Per-peer common values. Stock writes also bump updated_at, so it cannot identify an edit. */
final class CustomCatalogEdits {
    private CustomCatalogEdits() {}
    private static final String ITEM="custom_item_id", VARIANT="custom_variant_id";
    // Full cloud rows omit SQL nulls. Only infer null for nullable columns present in
    // every supported baseline. A missing newer column can mean an older peer.
    private static final Set<String> NULLABLE=Set.of("size","color","fixed_price","description",
            "area_price","area_price_unit","dimension_unit","max_width","max_length",
            "template_width","template_height","template_unit");
    private static final List<String> COMMON=List.of("is_active","size","color","fixed_price",
            "template_width","template_height","template_unit");
    private static final List<String> PARENT=List.of("is_archived","item_name","description","sell_in_pos",
            "product_type","pricing_type","area_price","area_price_unit","dimension_unit","max_width",
            "max_length","minimum_deposit_percent","template_uses_order_area","is_shirt","is_sublimation",
            "is_business_cards","is_large_format_printing","is_laser");

    static boolean identity(JsonObject a,JsonObject b) throws SQLException {
        return text(b,"created_at")!=null && text(b,"sku")!=null && !text(b,"sku").isBlank()
                && text(b,"sku").equalsIgnoreCase(text(a,"sku"))
                && timestamp(a,"created_at").equals(timestamp(b,"created_at"))
                && Objects.equals(text(a,"barcode"),text(b,"barcode"));
    }

    static boolean refresh(Connection c,int origin,CatalogSource source,JsonObject item) throws SQLException {
        if (!item.has("additional_image_urls") || text(item,"created_at")==null) return false;
        // Resolve lazy cloud reads before taking local locks.
        if (flag(item,"has_variants")) source.rows("custom_order_item_variants");
        source.rows("image_assets");
        c.setAutoCommit(false);
        try {
            try(var s=c.createStatement()){s.execute("SELECT pg_advisory_xact_lock(728493,0)");}
            boolean changed=merge(c,origin,source,item);
            c.commit();
            return changed;
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            throw e;
        } finally { c.setAutoCommit(true); }
    }

    static boolean merge(Connection c,int origin,CatalogSource source,JsonObject item) throws SQLException {
        if (!item.has("additional_image_urls") || text(item,"created_at")==null) return false;
        var rows=CustomCatalogPhotos.read(c,text(item,"sku"),true);
        if (rows.isEmpty() || !identity(rows.get(0),item)) throw new SQLException("Custom item identity changed.");
        var parent=rows.get(0);
        boolean changed=edit(c,origin,source,parent,item);
        if (flag(parent,"has_variants") && flag(item,"has_variants")) {
            for(var remote:source.rows("custom_order_item_variants")) {
                if (!Objects.equals(text(remote,ITEM),text(item,ITEM))) continue;
                for(var local:rows.subList(1,rows.size())) {
                    if (!identity(local,remote)) continue;
                    changed |= edit(c,origin,source,local,remote);
                    break;
                }
            }
        }
        if (changed) {
            var after=CustomCatalogPhotos.read(c,text(item,"sku"),false);
            if (after.size()!=rows.size()) throw new SQLException("Custom item structure changed.");
            for(int i=0;i<rows.size();i++)
                for(String key:List.of("quantity_on_hand","sold_quantity","reorder_level"))
                    if(!Objects.equals(rows.get(i).get(key),after.get(i).get(key)))
                        throw new SQLException("Custom edit would change stock totals.");
        }
        return changed;
    }

    private static JsonElement value(JsonObject row,String field,JsonElement type) {
        if (!row.has(field) || row.get(field).isJsonNull()) return JsonNull.INSTANCE;
        if (field.startsWith("is_") || field.equals("sell_in_pos") || field.equals("template_uses_order_area"))
            return new JsonPrimitive(flag(row,field));
        if ((type.isJsonPrimitive() && type.getAsJsonPrimitive().isNumber())
                || field.endsWith("_price") || field.startsWith("max_") || field.endsWith("_percent")
                || field.equals("template_width") || field.equals("template_height"))
            return new JsonPrimitive(row.get(field).getAsBigDecimal().stripTrailingZeros());
        return row.get(field);
    }

    private static boolean accept(JsonObject state,String key,JsonElement here,JsonElement there) throws SQLException {
        if (here.equals(there)) { state.add(key,here); return false; }
        if (!state.has(key) || state.get(key).equals(there)) return false;
        if (!state.get(key).equals(here)) throw new SQLException("Concurrent custom edits to "+key+" need review.");
        state.add(key,there);
        return true;
    }

    private static boolean edit(Connection c,int origin,CatalogSource source,JsonObject local,JsonObject remote) throws SQLException {
        boolean variant=local.has(VARIANT);
        String id=variant?VARIANT:ITEM;
        String table=variant?"custom_order_item_variants":"custom_order_items";
        String key="custom-catalog-v1:"+origin+":"+id+":"+text(local,id)+":"+text(remote,id)+":"
                +text(local,"sku")+":"+timestamp(local,"created_at");
        JsonObject state=new JsonObject();
        try(var p=c.prepareStatement("SELECT state_value FROM image_sync_state WHERE state_key=? FOR UPDATE")){
            p.setString(1,key);
            try(var r=p.executeQuery()){if(r.next())state=JsonParser.parseString(r.getString(1)).getAsJsonObject();}
        }
        var original=state.deepCopy();
        if (state.size()==0 && (variant ? !CustomCatalogPhotos.same(local,remote,true)
                : !Objects.equals(text(local,"item_name"),text(remote,"item_name"))))
            throw new SQLException("Unconfirmed custom item identity.");
        if (source.completedAt()==null || (state.has("seen") &&
                source.completedAt().isBefore(timestamp(state,"seen")))) throw new SQLException("Stale catalogue snapshot.");
        var fields=new ArrayList<>(COMMON);
        if(variant) fields.add("variant_name"); else fields.addAll(PARENT);
        var patch=new JsonObject();
        for(String f:fields) {
            if (!local.has(f) || (!remote.has(f) && !NULLABLE.contains(f))) continue;
            var here=value(local,f,local.get(f));
            var there=value(remote,f,here);
            if(accept(state,f,here,there)) patch.add(f,there);
        }
        if (remote.has("additional_image_urls") && !remote.get("additional_image_urls").isJsonNull()) {
            var assets=new ArrayList<JsonObject>();
            collectAssets(source,remote,Set.of("CUSTOM_ITEM","CUSTOM_VARIANT"),assets);
            var here=new JsonArray();
            for(String ref:CustomCatalogPhotos.refs(local)) {
                if(!ImageAssetReference.isAssetReference(ref)) throw new SQLException("Unverified local artwork.");
                try(var p=c.prepareStatement("SELECT lower(sha256) FROM image_assets WHERE asset_id=? AND access_level='PUBLIC'")){
                    p.setObject(1,ImageAssetReference.assetId(ref));
                    try(var r=p.executeQuery()){
                        if(!r.next() || r.getString(1)==null) throw new SQLException("Missing local photo hash.");
                        here.add(r.getString(1));
                    }
                }
            }
            var there=new JsonArray();
            if(assets.size()!=CustomCatalogPhotos.refs(remote).size()) throw new SQLException("Unverified remote artwork.");
            for(var a:assets) {
                String hash=text(a,"sha256");
                if(!"PUBLIC".equals(text(a,"access_level")) || !"ACTIVE".equals(text(a,"lifecycle_status"))
                        || !"PRESENT".equals(text(a,"cloud_status")) || hash==null || !hash.matches("(?i)[a-f0-9]{64}"))
                    throw new SQLException("Waiting for custom artwork.");
                there.add(hash.toLowerCase(Locale.ROOT));
            }
            if(accept(state,"photos",here,there) || (!state.has("photos") && here.isEmpty() && !there.isEmpty())) {
                for(var asset:assets) ensureAsset(c,asset);
                var mapped=ProductImageIdentity.photos(c,remote);
                patch.add("image_url",mapped.get("image_url"));
                patch.add("additional_image_urls",mapped.get("additional_image_urls"));
                state.add("photos",there);
            }
        }
        if(patch.size()>0) {
            // Only the constant allowlist above can contribute SQL identifiers.
            var set=new StringJoiner(",");
            for(String f:patch.keySet()) set.add(f+"=incoming."+f);
            try(var p=c.prepareStatement("UPDATE "+table+" t SET "+set+",updated_at=now() FROM "+
                    "jsonb_populate_record(NULL::"+table+",?::jsonb) incoming WHERE t."+id+"=?")){
                p.setString(1,patch.toString());
                p.setLong(2,local.get(id).getAsLong());
                if(p.executeUpdate()!=1) throw new SQLException("Missing custom item.");
            }
        }
        if(!original.equals(state)){
            state.addProperty("seen",source.completedAt().toString());
            try(var p=c.prepareStatement("""
                    INSERT INTO image_sync_state(state_key,state_value) VALUES(?,?)
                    ON CONFLICT(state_key) DO UPDATE SET state_value=excluded.state_value,updated_at=now()
                    """)){
                p.setString(1,key);p.setString(2,state.toString());p.executeUpdate();
            }
        }
        return patch.size()>0;
    }
}
