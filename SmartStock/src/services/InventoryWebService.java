package services;

import com.google.gson.JsonObject;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Read-only catalogue shared by the LAN app and the approved employee gateway. */
final class InventoryWebService {
    static final String PUBLIC_URL="https://inventory.deckers.gy/employees/inventory.html";
    private InventoryWebService() { }

    static Object search(Connection c, int user, int location, JsonObject body) throws Exception {
        var result=page(c,user,location,body);
        if(!result.containsKey("photo")) result.put("branding",OrdersWebBranding.load(location));
        return result;
    }
    static Map<String,Object> page(Connection c,int user,int location,JsonObject body)throws Exception {
        if (!LanInventoryService.hasPermission(c,user,"VIEW_INVENTORY"))
            throw new SecurityException("Your account needs View Inventory permission.");
        try(var p=c.prepareStatement("SELECT 1 FROM user_locations WHERE user_id=? AND location_id=?")) {
            p.setInt(1,user);p.setInt(2,location);
            try(var r=p.executeQuery()){if(!r.next())throw new SecurityException("This store is not assigned to your account.");}
        }
        return catalogue(c,location,body,LanInventoryService.hasPermission(c,user,"VIEW_VENDOR"));
    }

    // Callers must authorize the principal and bind the branch before entering this shared query.
    static Map<String,Object> catalogue(Connection c,int location,JsonObject body,boolean vendorSearch)throws Exception {
        if(body.has("photoId")) return photo(c,body);
        String query=value(body,"query"),kind=value(body,"kind"),stock=value(body,"stock");
        if(query.length()>300 || !java.util.Set.of("","product","custom").contains(kind)
                || !java.util.Set.of("","in","low","out").contains(stock))
            throw new IllegalArgumentException("Invalid inventory search.");
        int offset=body.has("offset")?body.get("offset").getAsInt():0;
        if(offset<0||offset>1000000)throw new IllegalArgumentException("Invalid page.");
        String sql=("""
            WITH matches AS (SELECT * FROM (
              SELECT 'product' kind,p.product_id id,p.name,COALESCE(p.description,'') description,
                COALESCE(p.sku,'') sku,COALESCE(p.barcode,'') barcode,COALESCE(p.size,'') size,
                COALESCE(p.color,'') color,COALESCE(p.price,0) price,
                COALESCE(i.quantity_on_hand,0) quantity,COALESCE(i.reorder_level,0) reorder,
                COALESCE(p.product_type,'INVENTORY') product_type,'FIXED' pricing_type,'' area_price_unit,COALESCE(item_classification.name,'') item_type_name,NULL::bigint parent_id
              FROM products p LEFT JOIN inventory i ON i.product_id=p.product_id AND i.location_id=?
              LEFT JOIN item_types item_classification ON item_classification.item_type_id=p.item_type_id
              WHERE %s
              UNION ALL
              SELECT 'custom',coi.custom_item_id,coi.item_name,COALESCE(coi.description,''),
                COALESCE(coi.sku,''),COALESCE(coi.barcode,''),COALESCE(coi.size,''),COALESCE(coi.color,''),
                COALESCE(coi.fixed_price,coi.area_price,0),COALESCE(custom_stock_value(coi.custom_item_id,NULL,__CUSTOM_STORE__,'quantity_on_hand'),0),
                COALESCE(custom_stock_value(coi.custom_item_id,NULL,__CUSTOM_STORE__,'reorder_level'),0),COALESCE(coi.product_type,'INVENTORY'),coi.pricing_type,COALESCE(coi.area_price_unit,''),COALESCE(item_classification.name,''),coi.custom_item_id
              FROM custom_order_items coi LEFT JOIN item_types item_classification ON item_classification.item_type_id=coi.item_type_id WHERE coi.is_active=TRUE AND coi.is_archived=FALSE
                AND COALESCE(coi.has_variants,FALSE)=FALSE AND %s
              UNION ALL
              SELECT 'variant',v.custom_variant_id,CONCAT_WS(' · ',coi.item_name,v.variant_name),
                COALESCE(coi.description,''),COALESCE(v.sku,''),COALESCE(v.barcode,''),
                COALESCE(NULLIF(v.size,''),coi.size,''),COALESCE(NULLIF(v.color,''),coi.color,''),
                COALESCE(v.fixed_price,coi.fixed_price,coi.area_price,0),COALESCE(custom_stock_value(v.custom_item_id,v.custom_variant_id,__CUSTOM_STORE__,'quantity_on_hand'),0),
                COALESCE(custom_stock_value(v.custom_item_id,v.custom_variant_id,__CUSTOM_STORE__,'reorder_level'),0),COALESCE(coi.product_type,'INVENTORY'),CASE WHEN v.fixed_price IS NOT NULL THEN 'FIXED' ELSE coi.pricing_type END,COALESCE(coi.area_price_unit,''),COALESCE(item_classification.name,''),coi.custom_item_id
              FROM custom_order_item_variants v JOIN custom_order_items coi ON coi.custom_item_id=v.custom_item_id
              LEFT JOIN item_types item_classification ON item_classification.item_type_id=coi.item_type_id
              WHERE v.is_active=TRUE AND coi.is_active=TRUE AND coi.is_archived=FALSE AND %s
            ) catalogue
            WHERE (?='' OR (?='product' AND kind='product') OR (?='custom' AND kind IN ('custom','variant')))
              AND (?='' OR (product_type='INVENTORY' AND
                ((?='in' AND quantity>0) OR (?='low' AND quantity>0 AND quantity<=reorder) OR (?='out' AND quantity<=0))))
            ORDER BY lower(name),kind,id LIMIT 61 OFFSET ?)
            SELECT m.*,cat.name category,b.name brand,p.flavor,g.name product_group,
              sl.name sales_shelf,st.name storage_shelf,
              CASE m.kind
                WHEN 'product' THEN (SELECT string_agg(barcode, ', ' ORDER BY barcode) FROM product_barcodes WHERE product_id=m.id)
                WHEN 'custom' THEN (SELECT string_agg(barcode, ', ' ORDER BY barcode) FROM custom_order_item_barcodes WHERE custom_item_id=m.id)
                ELSE (SELECT string_agg(barcode, ', ' ORDER BY barcode) FROM custom_order_item_variant_barcodes WHERE custom_variant_id=m.id)
              END extra_barcodes,
              ci.max_width,ci.max_length,ci.dimension_unit,ci.minimum_deposit_percent,ci.sell_in_pos,
              COALESCE(p.created_at,v.created_at,ci.created_at)::date::text created,
              COALESCE(p.updated_at,v.updated_at,ci.updated_at)::date::text updated,
              __PHOTOS__
            FROM matches m
            LEFT JOIN products p ON m.kind='product' AND p.product_id=m.id
            LEFT JOIN custom_order_items ci ON ci.custom_item_id=m.parent_id
            LEFT JOIN custom_order_item_variants v ON m.kind='variant' AND v.custom_variant_id=m.id
            LEFT JOIN categories cat ON cat.category_id=COALESCE(p.category_id,ci.category_id)
            LEFT JOIN item_brands b ON b.brand_id=COALESCE(p.brand_id,v.brand_id,ci.brand_id)
            LEFT JOIN product_groups g ON g.group_id=p.group_id
            LEFT JOIN product_shelf_assignments a ON a.product_id=p.product_id AND a.location_id=__CUSTOM_STORE__
            LEFT JOIN shelf_locations sl ON sl.shelf_location_id=a.shelf_location_id
            LEFT JOIN shelf_locations st ON st.shelf_location_id=a.storage_shelf_location_id
            ORDER BY lower(m.name),m.kind,m.id
            """).replace("__PHOTOS__",PHOTO_COLUMNS).replace("__CUSTOM_STORE__",Integer.toString(location)).formatted(ProductSearchHelper.predicate("p",location,query,vendorSearch),
                ProductSearchHelper.customItemPredicate("coi",query),ProductSearchHelper.customVariantPredicate("coi","v",query));
        var rows=new ArrayList<Map<String,Object>>();
        try(var p=c.prepareStatement(sql)) {
            p.setInt(1,location);int n=ProductSearchHelper.bindTokens(p,2,query);
            n=ProductSearchHelper.bindTokens(p,n,query);n=ProductSearchHelper.bindTokens(p,n,query);
            for(String s:new String[]{kind,kind,kind,stock,stock,stock,stock})p.setString(n++,s);
            p.setInt(n,offset);
            try(var r=p.executeQuery()) {
                while(r.next()) {
                    var row=new LinkedHashMap<String,Object>();
                    for(String key:new String[]{"kind","id","name","description","sku","barcode","size","color","price","quantity","reorder","product_type","pricing_type","area_price_unit","item_type_name",
                            "category","brand","flavor","product_group","sales_shelf","storage_shelf","extra_barcodes",
                            "max_width","max_length","dimension_unit","minimum_deposit_percent","sell_in_pos","created","updated"})
                        row.put(key,r.getObject(key));
                    row.put("photoCount",photos(r).size());
                    rows.add(row);
                }
            }
        }
        boolean more=rows.size()>60;if(more)rows.remove(60);
        return new LinkedHashMap<>(Map.of("items",rows,"hasMore",more,"nextOffset",offset+rows.size(),"locationId",location));
    }
    private static final String PHOTO_COLUMNS="""
            p.image_url product_photo,p.additional_image_urls::text product_gallery,
            v.image_url variant_photo,v.additional_image_urls::text variant_gallery,
            ci.image_url custom_photo,ci.additional_image_urls::text custom_gallery
            """;

    private static java.util.List<String> photos(java.sql.ResultSet r)throws Exception {
        var photos=new java.util.LinkedHashSet<String>();
        for(String prefix:new String[]{"product","variant","custom"}) {
            String primary=r.getString(prefix+"_photo");
            if(primary!=null && !primary.isBlank())photos.add(primary);
            for(String ref:CatalogPhotoGalleryService.parse(r.getString(prefix+"_gallery")))
                if(!ref.isBlank())photos.add(ref);
            if(!photos.isEmpty())break;
        }
        return java.util.List.copyOf(photos);
    }

    // Resolve only photos attached to an active item. Never accept client asset references.
    private static Map<String,Object> photo(Connection c,JsonObject body)throws Exception {
        long id=Long.parseLong(value(body,"photoId"));
        int index=Integer.parseInt(value(body,"photoIndex"));
        String kind=value(body,"kind");
        if(id<=0 || index<0 || index>20 || !java.util.Set.of("product","custom","variant").contains(kind))
            throw new IllegalArgumentException("Invalid inventory photo.");
        String sql="""
            SELECT %s
            FROM (VALUES (?,?)) AS m(kind,id)
            LEFT JOIN products p ON m.kind='product' AND p.product_id=m.id AND p.is_active
            LEFT JOIN custom_order_item_variants v ON m.kind='variant' AND v.custom_variant_id=m.id AND v.is_active
            LEFT JOIN custom_order_items ci ON ci.is_active AND NOT ci.is_archived AND
              ((m.kind='custom' AND NOT ci.has_variants AND ci.custom_item_id=m.id) OR ci.custom_item_id=v.custom_item_id)
            WHERE p.product_id IS NOT NULL OR ci.custom_item_id IS NOT NULL
            """.formatted(PHOTO_COLUMNS);
        JsonObject manifest;
        try(var p=c.prepareStatement(sql)){
            p.setString(1,kind);p.setLong(2,id);
            try(var r=p.executeQuery()){
                if(!r.next())return Map.of("photo","");
                var refs=photos(r);
                if(index>=refs.size())return Map.of("photo","");
                String category=switch(kind){
                    case "product" -> "PRODUCT";
                    case "variant" -> "CUSTOM_VARIANT";
                    default -> "CUSTOM_ITEM";
                };
                manifest=ServerImageAssetService.storefrontManifest(c,refs.get(index),category);
                if(manifest==null && kind.equals("variant"))
                    manifest=ServerImageAssetService.storefrontManifest(c,refs.get(index),"CUSTOM_ITEM");
            }
        }
        if(manifest==null)return Map.of("photo","");
        try {
            var asset=ServerImageAssetService.loadStorefrontSnapshot(manifest);
            if(body.has("thumbnail") && body.get("thumbnail").getAsBoolean())
                return Map.of("photo",thumbnail(asset.bytes()));
            return Map.of("photo","data:"+asset.contentType()+";base64,"+java.util.Base64.getEncoder().encodeToString(asset.bytes()));
        } catch(java.io.IOException unavailable) {
            return Map.of("photo","");
        }
    }

    static String thumbnail(byte[] bytes)throws java.io.IOException {
        try(var input=javax.imageio.ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(bytes))){
            var readers=javax.imageio.ImageIO.getImageReaders(input);
            if(!readers.hasNext())return "";
            var reader=readers.next();
            try {
                reader.setInput(input);
                int step=Math.max(1,(Math.max(reader.getWidth(0),reader.getHeight(0))+159)/160);
                var options=reader.getDefaultReadParam();
                options.setSourceSubsampling(step,step,0,0);
                var image=reader.read(0,options);
                var output=new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(image,"png",output);
                return "data:image/png;base64,"+java.util.Base64.getEncoder().encodeToString(output.toByteArray());
            } finally {reader.dispose();}
        }
    }

    private static String value(JsonObject b,String key){return b.has(key)&&!b.get(key).isJsonNull()?b.get(key).getAsString().trim():"";}
}
