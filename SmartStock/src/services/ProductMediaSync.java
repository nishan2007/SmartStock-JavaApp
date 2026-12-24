package services;

import com.google.gson.JsonObject;
import java.sql.*;
import java.util.*;
import static services.CrossStoreProductSyncService.*;

/** Approval events use the shared product route, but never replace an entire product.
 * A separate ID field makes older receivers retain the event for retry instead of
 * treating a photo approval as authorization to change a price. */
final class ProductMediaSync {
    private ProductMediaSync() {}

    private static final List<String> AD_ORDER =
            List.of("ad_square","ad_portrait","ad_story","ad_landscape");

    // Sort only approved ad slots. Store-local asset IDs and approval arrival times
    // are not stable across peers. Never move an ordinary gallery photo.
    static List<String> ordered(List<String> gallery, Map<String,String> coverage) {
        Map<String,Integer> rank=new HashMap<>();
        for (int i=0;i<AD_ORDER.size();i++) {
            String ref=coverage.get(AD_ORDER.get(i));
            if (ref!=null && !ref.isBlank()) rank.putIfAbsent(ref,i);
        }
        var ads=gallery.stream().filter(rank::containsKey).sorted(Comparator.comparingInt(rank::get)).iterator();
        return gallery.stream().map(ref->rank.containsKey(ref)?ads.next():ref).toList();
    }

    static List<String> ordered(Connection c,long id,List<String> gallery) throws SQLException {
        if (gallery.size()<2) return gallery;
        var coverage=new HashMap<String,String>();
        try(var p=c.prepareStatement("SELECT image_kind,image_reference FROM product_image_coverage WHERE product_id=?")){
            p.setLong(1,id);
            try(var r=p.executeQuery()){while(r.next())coverage.put(r.getString(1),r.getString(2));}
        }
        return ordered(gallery,coverage);
    }

    static boolean reorder(Connection c,long id) throws SQLException {
        try(var p=c.prepareStatement("SELECT additional_image_urls::text FROM products WHERE product_id=? FOR UPDATE")){
            p.setLong(1,id);
            try(var r=p.executeQuery()){
                if(!r.next()) throw new SQLException("Missing gallery owner.");
                var gallery=CatalogPhotoGalleryService.parse(r.getString(1));
                var next=ordered(c,id,gallery);
                if(next.equals(gallery))return false;
                try(var u=c.prepareStatement("UPDATE products SET additional_image_urls=?::jsonb WHERE product_id=?")){
                    u.setString(1,new com.google.gson.Gson().toJson(next));
                    u.setLong(2,id);
                    if(u.executeUpdate()!=1)throw new SQLException("Gallery changed during ordering.");
                }
                return true;
            }
        }
    }

    static void announce(Connection c,long id,String kind,String ref,int width,int height,
                         int location,UUID device,int user) throws SQLException {
        if (AD_ORDER.contains(kind)) reorder(c,id);
        try (var p=c.prepareStatement("SELECT catalog_uid,updated_at,now() FROM products WHERE product_id=?")) {
            p.setLong(1,id);
            try (var r=p.executeQuery()) {
                if (!r.next()) throw new SQLException("Missing media owner.");
                SyncOutboxService.recordEvent(c,"PRODUCT_UPDATED",Map.of(
                        "media_product_id",id,"location_id",location,"catalog_uid",r.getString(1),
                        "catalog_updated_at",r.getTimestamp(2).toInstant(),"approved_at",r.getTimestamp(3).toInstant(),
                        "kind",kind,"reference",ref,"width",width,"height",height),location,device.toString(),user);
            }
        }
    }

    static ProductPlan plan(CatalogSource source,int id,JsonObject event) throws SQLException {
        JsonObject product=find(source,"products","product_id",Integer.toString(id));
        String kind=text(event,"kind"), ref=text(event,"reference");
        if (!Set.of("main","ad_square","ad_portrait","ad_story","ad_landscape").contains(kind)
                || !UUID.fromString(text(event,"catalog_uid")).equals(UUID.fromString(text(product,"catalog_uid")))
                || "SMARTSTOCK-MISC".equals(text(product,"sku")))
            throw new SQLException("Invalid product media identity.");
        var gallery=product.get("additional_image_urls");
        boolean attached=ref.equals(text(product,"image_url")) || (!"main".equals(kind)
                && gallery!=null && !gallery.isJsonNull()
                && CatalogPhotoGalleryService.parse(gallery.isJsonArray()?gallery.toString():gallery.getAsString()).contains(ref));
        // A later edit may have removed or superseded the approved photo.
        if (!attached || Set.of("false","f").contains(String.valueOf(text(product,"is_active"))))
            return new ProductPlan(product,List.of(),List.of(),List.of());
        JsonObject asset=find(source,"image_assets","asset_id",ImageAssetReference.assetId(ref).toString()).deepCopy();
        if (!"PRODUCT".equals(text(asset,"category")) || !"PUBLIC".equals(text(asset,"access_level"))
                || Set.of("DELETED","DELETE_PENDING").contains(String.valueOf(text(asset,"lifecycle_status"))))
            throw new SQLException("Invalid approved product image.");
        asset.addProperty("local_status","MISSING");
        return new ProductPlan(product,List.of(),List.of(asset),List.of());
    }

    static void apply(Connection c,ProductPlan plan,JsonObject event) throws SQLException {
        if (plan.assets().isEmpty()) return;
        String kind=text(event,"kind");
        Timestamp approved=Timestamp.from(timestamp(event,"approved_at"));
        int id;
        String main;
        List<String> gallery;
        try (var p=c.prepareStatement("""
                SELECT product_id,image_url,additional_image_urls::text,is_active FROM products
                WHERE catalog_uid=? AND sku<>'SMARTSTOCK-MISC' FOR UPDATE
                """)) {
            p.setObject(1,UUID.fromString(text(plan.product(),"catalog_uid")));
            try (var r=p.executeQuery()) {
                if (!r.next()) throw new SQLException("Waiting for the product before applying its media.");
                if (!r.getBoolean(4)) return;
                id=r.getInt(1);
                main=r.getString(2);
                gallery=CatalogPhotoGalleryService.parse(r.getString(3));
            }
        }
        ensureAsset(c,plan.assets().get(0));
        String ref=ProductImageIdentity.reference(c,text(event,"reference"));
        List<String> next=new ArrayList<>(gallery);
        if ("main".equals(kind)) {
            if (ref.equals(main)) return;
            try (var p=c.prepareStatement("""
                    SELECT 1 FROM catalog_studio_reviews WHERE product_id=? AND decision='imported'
                    AND reference=? AND updated_at>?
                    """)) {
                p.setInt(1,id); p.setString(2,main); p.setTimestamp(3,approved);
                try (var r=p.executeQuery()) { if (r.next()) return; }
            }
            next.remove(ref);
            if (main!=null && !main.isBlank() && !next.contains(main)) next.add(main);
            main=ref;
        } else {
            try (var p=c.prepareStatement("""
                    INSERT INTO product_image_coverage(product_id,image_kind,image_reference,pixel_width,pixel_height,approved_at)
                    VALUES(?,?,?,?,?,?) ON CONFLICT(product_id,image_kind) DO UPDATE SET
                    image_reference=excluded.image_reference,pixel_width=excluded.pixel_width,
                    pixel_height=excluded.pixel_height,approved_by_user_id=NULL,approved_at=excluded.approved_at
                    WHERE product_image_coverage.approved_at<excluded.approved_at
                    """)) {
                p.setInt(1,id); p.setString(2,kind); p.setString(3,ref);
                p.setInt(4,event.get("width").getAsInt()); p.setInt(5,event.get("height").getAsInt());
                p.setTimestamp(6,approved);
                if (p.executeUpdate()==0) return;
            }
            if (!ref.equals(main) && !next.contains(ref)) next.add(ref);
            next=ordered(c,id,next);
            if (next.equals(gallery)) return;
        }
        try (var p=c.prepareStatement("UPDATE products SET image_url=?,additional_image_urls=?::jsonb WHERE product_id=?")) {
            p.setString(1,main);
            p.setString(2,new com.google.gson.Gson().toJson(CatalogPhotoGalleryService.normalize(main,next)));
            p.setInt(3,id);
            p.executeUpdate();
        }
    }
}
