package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.postgresql.util.PSQLException;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Server-only custom-order catalog administration with named domain operations. */
public final class LanCustomOrderCatalogAdminService {
    private static final Gson GSON=LanJson.create();
    private LanCustomOrderCatalogAdminService(){}

    static final class ItemNameConflict extends SQLException {
        ItemNameConflict(PSQLException cause) {
            super("A custom item with this name already exists. Edit the existing item or enter a different name.",
                    cause.getSQLState(), cause);
        }
    }

    public static State load(Connection c,int locationId)throws SQLException{
        boolean posColumn=columnExists(c,"custom_order_items","sell_in_pos");
        List<Item>items=new ArrayList<>();
        try(PreparedStatement ps=c.prepareStatement(("""
                SELECT ci.custom_item_id,ci.item_name,COALESCE(ci.size,''),COALESCE(ci.color,''),COALESCE(ci.sku,''),COALESCE(ci.barcode,''),COALESCE(ci.description,''),COALESCE(ci.image_url,''),
                       COALESCE(ci.product_type,'INVENTORY'),COALESCE(ci.pricing_type,'VARIABLE'),ci.fixed_price,COALESCE(ci.area_price_unit,'SQ_FT'),
                       COALESCE(ci.dimension_unit,'IN'),ci.max_width,ci.max_length,COALESCE(ci.has_variants,FALSE),COALESCE(custom_stock_value(ci.custom_item_id,NULL,__CUSTOM_STORE__,'quantity_on_hand'),0),
                       COALESCE(custom_stock_value(ci.custom_item_id,NULL,__CUSTOM_STORE__,'reorder_level'),0),COALESCE(ci.is_active,TRUE),ci.category_id,COALESCE(cat.name,''),COALESCE(it.name,''),COALESCE(br.name,''),%s,
                       ci.additional_image_urls::text,ci.template_width,ci.template_height,ci.template_unit,ci.template_uses_order_area,ci.created_at,ci.is_archived,ci.is_shirt,ci.shirt_designer_config::text,ci.is_sublimation,ci.is_business_cards,ci.is_large_format_printing,ci.is_laser,assignment.category_id::text,ci.heating_settings::text
                FROM custom_order_items ci LEFT JOIN storefront.custom_item_category_assignments assignment ON assignment.custom_item_id=ci.custom_item_id LEFT JOIN categories cat ON cat.category_id=ci.category_id
                LEFT JOIN item_types it ON it.item_type_id=ci.item_type_id LEFT JOIN item_brands br ON br.brand_id=ci.brand_id
                ORDER BY ci.is_active DESC,ci.item_name
                """).replace("__CUSTOM_STORE__",Integer.toString(locationId)).formatted(posColumn?"COALESCE(ci.sell_in_pos,FALSE)":"FALSE"));ResultSet rs=ps.executeQuery()){while(rs.next()){long id=rs.getLong(1);Integer category=(Integer)rs.getObject(20);var heatingPresets=readHeatingPresets(rs.getString(39));items.add(new Item(id,rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getString(10),rs.getBigDecimal(11),rs.getString(12),rs.getString(13),rs.getBigDecimal(14),rs.getBigDecimal(15),rs.getBoolean(16),rs.getBigDecimal(17),rs.getBigDecimal(18),rs.getBoolean(19),category,rs.getString(21),rs.getString(22),rs.getString(23),rs.getBoolean(24),barcodes(c,id),variants(c,id,locationId),CatalogPhotoGalleryService.parse(rs.getString(25)),rs.getBigDecimal(26),rs.getBigDecimal(27),rs.getString(28),rs.getBoolean(29),createdAt(rs,30),rs.getBoolean(31),rs.getBoolean(32),com.google.gson.JsonParser.parseString(rs.getString(33)).getAsJsonObject(),ShirtDesignerService.readiness(c,id,rs.getBoolean(32),com.google.gson.JsonParser.parseString(rs.getString(33)).getAsJsonObject()),rs.getBoolean(34),rs.getBoolean(35),rs.getBoolean(36),rs.getBoolean(37),rs.getString(38),firstHeatingPreset(heatingPresets),heatingPresets));}}
        List<Material>materials=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("SELECT print_material_id,material_name,COALESCE(description,''),is_active,available_colors::text FROM custom_order_print_materials ORDER BY is_active DESC,material_name");ResultSet rs=ps.executeQuery()){while(rs.next())materials.add(new Material(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getBoolean(4),PrintMaterialColors.checked(com.google.gson.JsonParser.parseString(rs.getString(5)).getAsJsonObject())));}
        List<Preset>presets=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("SELECT print_size_preset_id,print_material_id,preset_name,COALESCE(pricing_mode,'FIXED_PRESET'),fixed_price,is_active,guide_width_in,guide_height_in FROM custom_order_print_size_presets ORDER BY print_material_id,is_active DESC,preset_name");ResultSet rs=ps.executeQuery()){while(rs.next())presets.add(new Preset(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getBigDecimal(5),rs.getBoolean(6),rs.getBigDecimal(7),rs.getBigDecimal(8)));}
        List<Placement>placements=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("SELECT design_placement_id,placement_name,sort_order,is_active FROM custom_order_design_placements ORDER BY is_active DESC,sort_order,placement_name");ResultSet rs=ps.executeQuery()){while(rs.next())placements.add(new Placement(rs.getLong(1),rs.getString(2),rs.getInt(3),rs.getBoolean(4)));}
        return new State(items,materials,presets,placements,CustomItemCategories.list(c),CustomOrderQuickPicks.definitions(c,false),CustomPrintType.load(c));
    }

    public static long mutate(Connection c,String action,JsonObject body,int locationId)throws Exception{return switch(action){
        case "SAVE_QUICK_PICK" -> CustomOrderQuickPicks.save(c,GSON.fromJson(body.get("quickPick"),CustomOrderQuickPicks.Definition.class));
        case "DEACTIVATE_QUICK_PICK" -> {
            if (!body.has("quickPickId")) throw new IllegalArgumentException("Select a Quick Pick.");
            yield CustomOrderQuickPicks.deactivate(c,body.get("quickPickId").getAsLong());
        }
        case"SAVE_TEMPLATE_SIZE"->TemplateSizeReview.save(c,body.getAsJsonObject("item"));
        case "SAVE_PRINT_TYPES" -> {
            var item = body.getAsJsonObject("item");
            long itemId = id(item, "itemId");
            CustomPrintType.replace(c, itemId, CustomPrintType.read(item));
            yield itemId;
        }
        case "SAVE_ITEM", "SAVE_ITEM_WITH_PRINT_TYPES" -> {
            try {
                var item = body.getAsJsonObject("item");
                var types = action.equals("SAVE_ITEM_WITH_PRINT_TYPES") ? CustomPrintType.read(item) : null;
                long itemId = saveItem(c,GSON.fromJson(item,ItemSave.class),locationId);
                ItemCustomerAccess.save(c,"item",itemId,item);
                if (types != null) CustomPrintType.replace(c, itemId, types);
                yield itemId;
            } catch (PSQLException e) {
                var error = e.getServerErrorMessage();
                if ("23505".equals(e.getSQLState()) && error != null
                        && "custom_order_items_item_name_key".equals(error.getConstraint())) {
                    throw new ItemNameConflict(e);
                }
                throw e;
            }
        }
        case"ARCHIVE_ITEM","RESTORE_ITEM"->{long itemId=id(body.getAsJsonObject("item"),"itemId");try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_items SET is_archived=?,updated_at=CURRENT_TIMESTAMP WHERE custom_item_id=?")){ps.setBoolean(1,action.equals("ARCHIVE_ITEM"));ps.setLong(2,itemId);if(ps.executeUpdate()!=1)throw new SQLException("Custom item was not found.");}yield itemId;}
        case"DEACTIVATE_ITEM"->{deactivate(c,"custom_order_items","custom_item_id",id(body,"itemId"));yield id(body,"itemId");}
        case "SAVE_VARIANT" -> {
            var variant = body.getAsJsonObject("variant");
            long id = saveVariantWithDesign(c,GSON.fromJson(variant,VariantSave.class),locationId);
            ItemCustomerAccess.save(c,"variant",id,variant);
            yield id;
        }
        case"EDIT_VARIANT_CELLS"->editVariantCells(c,body,locationId);
        case"DEACTIVATE_VARIANT"->{deactivate(c,"custom_order_item_variants","custom_variant_id",id(body,"variantId"));yield id(body,"variantId");}
        case"SAVE_MATERIAL"->saveMaterial(c,GSON.fromJson(body.get("material"),MaterialSave.class));
        case"DEACTIVATE_MATERIAL"->{deactivate(c,"custom_order_print_materials","print_material_id",id(body,"materialId"));yield id(body,"materialId");}
        case"SAVE_PRESET"->savePreset(c,GSON.fromJson(body.get("preset"),PresetSave.class));
        case"DEACTIVATE_PRESET"->{deactivate(c,"custom_order_print_size_presets","print_size_preset_id",id(body,"presetId"));yield id(body,"presetId");}
        case"SAVE_PLACEMENT"->savePlacement(c,GSON.fromJson(body.get("placement"),PlacementSave.class));
        case"DEACTIVATE_PLACEMENT"->{deactivate(c,"custom_order_design_placements","design_placement_id",id(body,"placementId"));yield id(body,"placementId");}
        default->throw new SQLException("The custom catalog action is invalid.");};}

    private static long saveItem(Connection c,ItemSave r,int locationId)throws SQLException{
        if(r==null||blank(r.name()))throw new IllegalArgumentException("Item name is required.");
        if(r.categoryId()!=null&&r.categoryId()<=0)throw new IllegalArgumentException("Choose a department for this item.");
        HeatingSettings[] heating = r.heatingPresets();
        if (heating != null) validateHeatingPresets(heating);
        else if (r.heatingSettings() != null) r.heatingSettings().validate();
        CustomItemCategories.validateAssignment(c,r.customCategoryId(),r.isShirt(),r.isSublimation(),r.isBusinessCards(),r.isLargeFormatPrinting(),r.isLaser());
        CustomItemCategory.requireSingle(r.isShirt(),r.isSublimation(),r.isBusinessCards(),r.isLargeFormatPrinting(),r.isLaser());
        Set<String> requestedBarcodes=new LinkedHashSet<>(r.extraBarcodes()==null?List.of():r.extraBarcodes());
        if(!blank(r.barcode()))requestedBarcodes.add(r.barcode());
        CatalogBarcodeService.requireAvailable(c,requestedBarcodes,null,r.itemId(),null);
        String product=one(r.productType(),List.of("INVENTORY","SERVICE","NON_INVENTORY"),"INVENTORY"),pricing=one(r.pricingType(),List.of("VARIABLE","FIXED","AREA"),"VARIABLE");
        boolean variants=r.hasVariants();BigDecimal qty=variants||!"INVENTORY".equals(product)?BigDecimal.ZERO:zero(r.quantity()),reorder=variants||!"INVENTORY".equals(product)?BigDecimal.ZERO:zero(r.reorderLevel());
        BigDecimal price=variants?null:r.fixedPrice();if(!variants&&List.of("FIXED","AREA").contains(pricing)&&price==null)throw new IllegalArgumentException("A price is required for fixed or area pricing.");
        if("AREA".equals(pricing)&&(positive(r.maxWidth())==false||positive(r.maxLength())==false))throw new IllegalArgumentException("Area-priced items require maximum width and length greater than zero.");
        requireTemplateDimensions(r.templateWidth(),r.templateHeight(),r.templateUnit(),false);
        if(r.templateUsesOrderArea()&&!"AREA".equals(pricing))throw new IllegalArgumentException("Order measurements can size the template only for area-priced items.");
        int categoryId=r.categoryId()==null?ItemDetailsService.ensureCustomDepartment(c):r.categoryId();int itemTypeId=ItemDetailsService.resolveItemType(c,categoryId,r.itemType());int brandId=ItemDetailsService.resolveBrand(c,r.brand());
        boolean update=r.itemId()!=null;String sql=update?"""
                UPDATE custom_order_items SET item_name=?,size=?,color=?,barcode=?,description=?,image_url=?,product_type=?,pricing_type=?,fixed_price=?,area_price=?,area_price_unit=?,dimension_unit=?,max_width=?,max_length=?,has_variants=?,is_active=?,category_id=?,item_type_id=?,brand_id=?,sell_in_pos=?,updated_at=CURRENT_TIMESTAMP WHERE custom_item_id=? RETURNING custom_item_id
                """:"""
                INSERT INTO custom_order_items(item_name,size,color,barcode,description,image_url,product_type,pricing_type,fixed_price,area_price,area_price_unit,dimension_unit,max_width,max_length,has_variants,is_active,category_id,item_type_id,brand_id,sell_in_pos) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING custom_item_id
                """;long itemId;try(PreparedStatement ps=c.prepareStatement(sql)){ps.setString(1,r.name().trim());ps.setString(2,nullIfBlank(r.size()));ps.setString(3,nullIfBlank(r.color()));ps.setString(4,nullIfBlank(r.barcode()));ps.setString(5,nullIfBlank(r.description()));ps.setString(6,nullIfBlank(r.imageUrl()));ps.setString(7,product);ps.setString(8,pricing);decimal(ps,9,price);decimal(ps,10,"AREA".equals(pricing)?price:null);ps.setString(11,"AREA".equals(pricing)?one(r.areaPriceUnit(),List.of("SQ_FT","SQ_IN","SQ_YD","SQ_M","SQ_CM"),"SQ_FT"):null);ps.setString(12,"AREA".equals(pricing)?one(r.dimensionUnit(),List.of("IN","FT","YD","M","CM"),"IN"):null);decimal(ps,13,"AREA".equals(pricing)?r.maxWidth():null);decimal(ps,14,"AREA".equals(pricing)?r.maxLength():null);ps.setBoolean(15,variants);ps.setBoolean(16,r.active());ps.setInt(17,categoryId);ps.setInt(18,itemTypeId);ps.setInt(19,brandId);ps.setBoolean(20,r.sellInPos());if(update)ps.setLong(21,r.itemId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("Custom item was not saved.");itemId=rs.getLong(1);}}
        if(!variants&&hasVariants(c,itemId))throw new IllegalArgumentException("Deactivate all variants before turning off variant tracking.");
        try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_items SET template_width=?,template_height=?,template_unit=?,template_uses_order_area=? WHERE custom_item_id=?")){
            decimal(ps,1,r.templateWidth());decimal(ps,2,r.templateHeight());ps.setString(3,r.templateUnit()==null||r.templateUnit().isBlank()?"IN":r.templateUnit());ps.setBoolean(4,r.templateUsesOrderArea());ps.setLong(5,itemId);ps.executeUpdate();
        }
        if(r.additionalImageUrls()!=null)CatalogPhotoGalleryService.save(c,"custom_order_items","custom_item_id",itemId,r.imageUrl(),r.additionalImageUrls());
        try(PreparedStatement ps=c.prepareStatement("DELETE FROM custom_order_item_barcodes WHERE custom_item_id=?")){ps.setLong(1,itemId);ps.executeUpdate();}
        Set<String>codes=new LinkedHashSet<>(r.extraBarcodes()==null?List.of():r.extraBarcodes());codes.removeIf(x->blank(x)||x.trim().equals(r.barcode()==null?"":r.barcode().trim()));try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_item_barcodes(custom_item_id,barcode) VALUES(?,?)")){for(String code:codes){ps.setLong(1,itemId);ps.setString(2,code.trim());ps.addBatch();}ps.executeBatch();}
        if((r.customCategoryId()!=null&&!r.customCategoryId().isBlank())||r.isShirt()!=null||r.isSublimation()!=null||r.isBusinessCards()!=null||r.isLargeFormatPrinting()!=null||r.isLaser()!=null){
            try(var p=c.prepareStatement("UPDATE custom_order_items SET is_shirt=?,is_sublimation=?,is_business_cards=?,is_large_format_printing=?,is_laser=?,heating_settings=CASE WHEN ? THEN heating_settings END WHERE custom_item_id=?")){
                p.setBoolean(1,Boolean.TRUE.equals(r.isShirt()));p.setBoolean(2,Boolean.TRUE.equals(r.isSublimation()));p.setBoolean(3,Boolean.TRUE.equals(r.isBusinessCards()));p.setBoolean(4,Boolean.TRUE.equals(r.isLargeFormatPrinting()));p.setBoolean(5,Boolean.TRUE.equals(r.isLaser()));p.setBoolean(6,Boolean.TRUE.equals(r.isSublimation()));p.setLong(7,itemId);p.executeUpdate();
            }
        }
        if(r.customCategoryId()!=null||r.isShirt()!=null||r.isSublimation()!=null||r.isBusinessCards()!=null||r.isLargeFormatPrinting()!=null||r.isLaser()!=null)CustomItemCategories.assign(c,itemId,r.customCategoryId());
        if (heating != null || r.heatingSettings() != null) saveHeatingPresets(c, itemId, heating, r.heatingSettings());
        if(r.shirtDesignerConfig()!=null){
            boolean shirt;try(var p=c.prepareStatement("SELECT is_shirt FROM custom_order_items WHERE custom_item_id=?")){p.setLong(1,itemId);try(var rows=p.executeQuery()){rows.next();shirt=rows.getBoolean(1);}}
            JsonObject config=ShirtDesignerService.configuration(r.shirtDesignerConfig(),false);
            if(shirt&&config.has("websiteEnabled")&&config.get("websiteEnabled").getAsBoolean()){
                config=ShirtDesignerService.configuration(config,true);ShirtDesignerService.validatePresets(c,config);
                if(!"INVENTORY".equals(product)||!"FIXED".equals(pricing))throw new IllegalArgumentException("Website shirts require Inventory as the product type and Fixed as the pricing type.");
            }
            try(var p=c.prepareStatement("UPDATE custom_order_items SET shirt_designer_config=?::jsonb WHERE custom_item_id=?")){p.setString(1,config.toString());p.setLong(2,itemId);p.executeUpdate();}
        }
        if(!variants)CustomItemStockService.set(c,itemId,null,locationId,qty,reorder);return itemId;
    }

    static HeatingSettings[] readHeatingPresets(String json) {
        if (json == null) return new HeatingSettings[0];
        JsonObject stored = JsonParser.parseString(json).getAsJsonObject();
        if (stored.has("presets")) return GSON.fromJson(stored.get("presets"), HeatingSettings[].class);
        return stored.isEmpty() ? new HeatingSettings[0] : new HeatingSettings[]{GSON.fromJson(stored, HeatingSettings.class)};
    }

    private static HeatingSettings firstHeatingPreset(HeatingSettings[] presets) {
        return presets.length == 0 ? null : presets[0];
    }

    private static void validateHeatingPresets(HeatingSettings[] presets) {
        if (presets.length > HeatingSettings.MAX_PRESETS) {
            throw new IllegalArgumentException("A sublimation item can have up to four heating presets.");
        }
        for (int index = 0; index < presets.length; index++) {
            if (presets[index] == null) continue;
            try {
                presets[index].validate();
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Heating preset " + (index + 1) + " — " + ex.getMessage(), ex);
            }
        }
    }

    private static void saveHeatingPresets(Connection c, long itemId, HeatingSettings[] presets,
                                           HeatingSettings legacy) throws SQLException {
        if (presets == null) {
            // Older clients edit only the first preset. The item save already holds the row lock.
            try (var statement = c.prepareStatement(
                    "SELECT heating_settings::text FROM custom_order_items WHERE custom_item_id=?")) {
                statement.setLong(1, itemId);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    var saved = readHeatingPresets(rows.getString(1));
                    presets = Arrays.copyOf(saved, Math.max(1, saved.length));
                }
            }
            var first = presets[0];
            presets[0] = legacy.isEmpty() || first == null ? legacy : new HeatingSettings(
                    legacy.timeSeconds(), legacy.pressure(), legacy.pressureKg(), legacy.temperature(),
                    legacy.temperatureUnit(), first.machine(), first.wrap());
        }
        presets = presets.clone();
        for (int index = 0; index < presets.length; index++) {
            if (presets[index] != null && presets[index].isEmpty()) presets[index] = null;
        }
        int length = presets.length;
        while (length > 0 && presets[length - 1] == null) length--;
        String json = null;
        if (length > 0) {
            var first = firstHeatingPreset(presets);
            // Keep the first preset readable by server versions that predate multiple presets.
            JsonObject stored = first == null ? new JsonObject() : GSON.toJsonTree(first).getAsJsonObject();
            stored.add("presets", GSON.toJsonTree(Arrays.copyOf(presets, length)));
            json = GSON.toJson(stored);
        }
        try (var statement = c.prepareStatement("""
                UPDATE custom_order_items SET heating_settings=?::jsonb WHERE custom_item_id=? AND is_sublimation
                """)) {
            statement.setString(1, json);
            statement.setLong(2, itemId);
            if (statement.executeUpdate() == 0 && json != null) {
                throw new IllegalArgumentException("Heating settings require a sublimation item.");
            }
        }
    }

    private static final Set<Set<String>> VARIANT_CELL_FIELDS = Set.of(
            Set.of("name"), Set.of("size"), Set.of("color"), Set.of("brand"), Set.of("barcode"),
            Set.of("extraBarcodes"), Set.of("fixedPrice"), Set.of("quantity"), Set.of("reorderLevel"), Set.of("active"),
            Set.of("templateWidth", "templateHeight", "templateUnit"), Set.of("templateUsesOrderArea"),
            Set.of("imageUrl", "additionalImageUrls"));

    private static long editVariantCells(Connection c, JsonObject body, int locationId) throws SQLException {
        long itemId = id(body, "itemId"), variantId = id(body, "variantId");
        if (!(body.get("changes") instanceof JsonObject changes) || !VARIANT_CELL_FIELDS.contains(changes.keySet())
                || !(body.get("expected") instanceof JsonObject expected) || !expected.keySet().equals(changes.keySet())) {
            throw new IllegalArgumentException("Choose a valid variant field to edit.");
        }
        // Lock in the same order as sales so an inline edit never writes back a balance read before a sale.
        CustomItemStockService.ensure(c, itemId, variantId, locationId);
        Variant current = variants(c, itemId, locationId).stream().filter(variant -> variant.variantId() == variantId)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("This variant is no longer available."));
        JsonObject merged = GSON.toJsonTree(current).getAsJsonObject();
        for (String field : changes.keySet()) {
            var saved = merged.has(field) ? merged.get(field) : com.google.gson.JsonNull.INSTANCE;
            if (!saved.equals(cellValue(expected, field))) {
                throw new IllegalArgumentException("This value changed on the store server. Review the updated row and try again.");
            }
            merged.add(field, cellValue(changes, field));
        }
        return saveVariantWithDesign(c, GSON.fromJson(merged, VariantSave.class), locationId);
    }

    private static com.google.gson.JsonElement cellValue(JsonObject cells, String field) {
        if (!(cells.get(field) instanceof com.google.gson.JsonArray value) || value.size() != 1) {
            throw new IllegalArgumentException("A variant cell must contain exactly one value.");
        }
        return value.get(0);
    }

    private static long saveVariantWithDesign(Connection c,VariantSave r,int locationId)throws SQLException{
        if(r==null||r.itemId()==null)throw new SQLException("Variant item is required.");
        if (r.variantId() != null) CustomItemStockService.ensure(c, r.itemId(), r.variantId(), locationId);
        if(Boolean.TRUE.equals(r.templateUsesOrderArea()))try(PreparedStatement p=c.prepareStatement("SELECT pricing_type FROM custom_order_items WHERE custom_item_id=?")){
            p.setLong(1,r.itemId());try(ResultSet rows=p.executeQuery()){if(!rows.next()||!"AREA".equals(rows.getString(1)))throw new SQLException("Order measurements can size the template only for area-priced variants.");}
        }
        long id=saveVariant(c,r,locationId);
        try(PreparedStatement p=c.prepareStatement("UPDATE custom_order_item_variants SET template_uses_order_area=? WHERE custom_variant_id=?")){
            if(r.templateUsesOrderArea()==null)p.setNull(1,Types.BOOLEAN);else p.setBoolean(1,r.templateUsesOrderArea());
            p.setLong(2,id);p.executeUpdate();
        }
        return id;
    }
    private static long saveVariant(Connection c,VariantSave r,int locationId)throws SQLException{if(r==null||r.itemId()==null||blank(r.name()))throw new SQLException("Variant item and name are required.");requireTemplateDimensions(r.templateWidth(),r.templateHeight(),r.templateUnit(),true);Set<String>requested=new LinkedHashSet<>(r.extraBarcodes()==null?List.of():r.extraBarcodes());if(!blank(r.barcode()))requested.add(r.barcode());CatalogBarcodeService.requireAvailable(c,requested,null,null,r.variantId());boolean update=r.variantId()!=null;String sql=update?"UPDATE custom_order_item_variants SET variant_name=?,size=?,color=?,barcode=?,image_url=?,fixed_price=?,is_active=?,updated_at=CURRENT_TIMESTAMP WHERE custom_variant_id=? RETURNING custom_variant_id":"INSERT INTO custom_order_item_variants(custom_item_id,variant_name,size,color,barcode,image_url,fixed_price,is_active) VALUES(?,?,?,?,?,?,?,?) RETURNING custom_variant_id";long id;try(PreparedStatement ps=c.prepareStatement(sql)){int i=1;if(!update)ps.setLong(i++,r.itemId());ps.setString(i++,r.name().trim());ps.setString(i++,nullIfBlank(r.size()));ps.setString(i++,nullIfBlank(r.color()));ps.setString(i++,nullIfBlank(r.barcode()));ps.setString(i++,nullIfBlank(r.imageUrl()));decimal(ps,i++,r.fixedPrice());ps.setBoolean(i++,r.active());if(update)ps.setLong(i,r.variantId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("Variant was not saved.");id=rs.getLong(1);}}try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_item_variants SET template_width=?,template_height=?,template_unit=? WHERE custom_variant_id=?")){decimal(ps,1,r.templateWidth());decimal(ps,2,r.templateHeight());ps.setString(3,r.templateWidth()==null?null:r.templateUnit());ps.setLong(4,id);ps.executeUpdate();}if(r.additionalImageUrls()!=null)CatalogPhotoGalleryService.save(c,"custom_order_item_variants","custom_variant_id",id,r.imageUrl(),r.additionalImageUrls());try(PreparedStatement ps=c.prepareStatement("DELETE FROM custom_order_item_variant_barcodes WHERE custom_variant_id=?")){ps.setLong(1,id);ps.executeUpdate();}Set<String>codes=new LinkedHashSet<>(r.extraBarcodes()==null?List.of():r.extraBarcodes());codes.removeIf(x->blank(x)||BarcodeNormalizer.normalize(x).equals(BarcodeNormalizer.normalize(r.barcode())));try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_item_variant_barcodes(custom_variant_id,barcode) VALUES(?,?)")){for(String code:codes){ps.setLong(1,id);ps.setString(2,BarcodeNormalizer.normalize(code));ps.addBatch();}ps.executeBatch();}try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_items SET has_variants=TRUE,fixed_price=NULL,area_price=NULL,updated_at=CURRENT_TIMESTAMP WHERE custom_item_id=?")){ps.setLong(1,r.itemId());ps.executeUpdate();}int brandId=blank(r.brand())?0:ItemDetailsService.resolveBrand(c,r.brand());try(PreparedStatement brand=c.prepareStatement("UPDATE custom_order_item_variants SET brand_id=? WHERE custom_variant_id=?")){if(brandId==0)brand.setNull(1,Types.INTEGER);else brand.setInt(1,brandId);brand.setLong(2,id);brand.executeUpdate();}CustomItemStockService.set(c,r.itemId(),id,locationId,zero(r.quantity()),zero(r.reorderLevel()));return id;}
    private static long saveMaterial(Connection c,MaterialSave r)throws SQLException{if(r==null||blank(r.name()))throw new SQLException("Material name is required.");return upsert(c,r.materialId(),"custom_order_print_materials","print_material_id","material_name=?,description=?,is_active=?,available_colors=COALESCE(?::jsonb,available_colors)",ps->{ps.setString(1,r.name().trim());ps.setString(2,nullIfBlank(r.description()));ps.setBoolean(3,r.active());ps.setString(4,r.availableColors()==null?null:PrintMaterialColors.checked(r.availableColors()).toString());},"material_name,description,is_active,available_colors","?,?,?,COALESCE(?::jsonb,'{}'::jsonb)",4);}
    static void validatePresetGuideSize(BigDecimal width,BigDecimal height)throws SQLException{
        if(width==null&&height==null)return;
        if(width==null||height==null||width.signum()<=0||height.signum()<=0||width.compareTo(BigDecimal.valueOf(60))>0||height.compareTo(BigDecimal.valueOf(60))>0||width.scale()>3||height.scale()>3)throw new SQLException("Enter both guide dimensions, greater than zero and at most 60 inches, with up to 3 decimal places.");
    }
    private static long savePreset(Connection c,PresetSave r)throws SQLException{if(r==null||r.materialId()==null||blank(r.name())||r.price()==null||r.price().signum()<0)throw new SQLException("Material, preset name, and non-negative price are required.");validatePresetGuideSize(r.widthIn(),r.heightIn());boolean update=r.presetId()!=null;String sql=update?"UPDATE custom_order_print_size_presets SET preset_name=?,pricing_mode=?,fixed_price=?,is_active=?,guide_width_in=COALESCE(?,guide_width_in),guide_height_in=COALESCE(?,guide_height_in),updated_at=CURRENT_TIMESTAMP WHERE print_size_preset_id=? RETURNING print_size_preset_id":"INSERT INTO custom_order_print_size_presets(print_material_id,preset_name,pricing_mode,fixed_price,is_active,guide_width_in,guide_height_in) VALUES(?,?,?,?,?,?,?) RETURNING print_size_preset_id";try(PreparedStatement ps=c.prepareStatement(sql)){int i=1;if(!update)ps.setLong(i++,r.materialId());ps.setString(i++,r.name().trim());ps.setString(i++,one(r.pricingMode(),List.of("FIXED_PRESET","PER_LINE"),"FIXED_PRESET"));ps.setBigDecimal(i++,r.price());ps.setBoolean(i++,r.active());ps.setBigDecimal(i++,r.widthIn());ps.setBigDecimal(i++,r.heightIn());if(update)ps.setLong(i,r.presetId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("Preset was not saved.");return rs.getLong(1);}}}
    private static long savePlacement(Connection c,PlacementSave r)throws SQLException{if(r==null||blank(r.name()))throw new SQLException("Placement name is required.");return upsert(c,r.placementId(),"custom_order_design_placements","design_placement_id","placement_name=?,sort_order=?,is_active=?",ps->{ps.setString(1,r.name().trim());ps.setInt(2,r.sortOrder());ps.setBoolean(3,r.active());},"placement_name,sort_order,is_active","?,?,?",3);}
    private static long upsert(Connection c,Long id,String table,String key,String assignments,Binder binder,String columns,String values,int count)throws SQLException{String sql=id==null?"INSERT INTO "+table+"("+columns+") VALUES("+values+") RETURNING "+key:"UPDATE "+table+" SET "+assignments+",updated_at=CURRENT_TIMESTAMP WHERE "+key+"=? RETURNING "+key;try(PreparedStatement ps=c.prepareStatement(sql)){binder.bind(ps);if(id!=null)ps.setLong(count+1,id);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("The record was not saved.");return rs.getLong(1);}}}
    private static void deactivate(Connection c,String table,String key,long id)throws SQLException{try(PreparedStatement ps=c.prepareStatement("UPDATE "+table+" SET is_active=FALSE,updated_at=CURRENT_TIMESTAMP WHERE "+key+"=?")){ps.setLong(1,id);if(ps.executeUpdate()!=1)throw new SQLException("The record was not found.");}}
    private static List<String>barcodes(Connection c,long id)throws SQLException{List<String>r=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("SELECT barcode FROM custom_order_item_barcodes WHERE custom_item_id=? ORDER BY barcode")){ps.setLong(1,id);try(ResultSet rs=ps.executeQuery()){while(rs.next())r.add(rs.getString(1));}}return r;}
    private static List<Variant>variants(Connection c,long id,int locationId)throws SQLException{List<Variant>r=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement(("SELECT v.custom_variant_id,COALESCE(v.sku,''),v.variant_name,COALESCE(v.size,''),COALESCE(v.color,''),COALESCE(br.name,''),COALESCE(v.barcode,''),COALESCE(v.image_url,''),v.fixed_price,custom_stock_value(v.custom_item_id,v.custom_variant_id,__CUSTOM_STORE__,'quantity_on_hand'),custom_stock_value(v.custom_item_id,v.custom_variant_id,__CUSTOM_STORE__,'reorder_level'),v.is_active,v.additional_image_urls::text,v.template_width,v.template_height,v.template_unit,v.template_uses_order_area,v.created_at FROM custom_order_item_variants v LEFT JOIN item_brands br ON br.brand_id=v.brand_id WHERE v.custom_item_id=? ORDER BY v.is_active DESC,v.variant_name").replace("__CUSTOM_STORE__",Integer.toString(locationId)))){ps.setLong(1,id);try(ResultSet rs=ps.executeQuery()){while(rs.next()){long variantId=rs.getLong(1);r.add(new Variant(variantId,id,rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getBigDecimal(9),rs.getBigDecimal(10),rs.getBigDecimal(11),rs.getBoolean(12),variantBarcodes(c,variantId),CatalogPhotoGalleryService.parse(rs.getString(13)),rs.getBigDecimal(14),rs.getBigDecimal(15),rs.getString(16),(Boolean)rs.getObject(17),createdAt(rs,18)));}}}return r;}
    private static void requireTemplateDimensions(BigDecimal width,BigDecimal height,String unit,boolean inherited){
        if(width==null&&height==null&&(inherited||unit==null||unit.isBlank()||List.of("IN","FT","YD","CM","M").contains(unit)))return;
        if(width==null||height==null||width.signum()<=0||height.signum()<=0||width.compareTo(new BigDecimal("10000"))>0||height.compareTo(new BigDecimal("10000"))>0||unit==null||!List.of("IN","FT","YD","CM","M").contains(unit))throw new IllegalArgumentException("Enter both template dimensions greater than zero and no more than 10,000 with a valid unit, or leave both blank.");
    }
    private static List<String>variantBarcodes(Connection c,long id)throws SQLException{List<String>r=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("SELECT barcode FROM custom_order_item_variant_barcodes WHERE custom_variant_id=? ORDER BY barcode")){ps.setLong(1,id);try(ResultSet rs=ps.executeQuery()){while(rs.next())r.add(rs.getString(1));}}return r;}
    private static boolean hasVariants(Connection c,long id)throws SQLException{try(PreparedStatement ps=c.prepareStatement("SELECT EXISTS(SELECT 1 FROM custom_order_item_variants WHERE custom_item_id=? AND is_active=TRUE)")){ps.setLong(1,id);try(ResultSet rs=ps.executeQuery()){rs.next();return rs.getBoolean(1);}}}
    private static boolean columnExists(Connection c,String table,String column)throws SQLException{try(PreparedStatement ps=c.prepareStatement("SELECT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name=? AND column_name=?)")){ps.setString(1,table);ps.setString(2,column);try(ResultSet rs=ps.executeQuery()){return rs.next()&&rs.getBoolean(1);}}}
    private static long id(JsonObject b,String k)throws SQLException{try{return b.get(k).getAsLong();}catch(Exception e){throw new SQLException(k+" is required.");}}
    private static String createdAt(ResultSet rows,int column)throws SQLException{var timestamp=rows.getTimestamp(column);return timestamp==null?null:timestamp.toInstant().toString();}
    private static boolean blank(String s){return s==null||s.isBlank();}private static String nullIfBlank(String s){return blank(s)?null:s.trim();}private static BigDecimal zero(BigDecimal v){return v==null?BigDecimal.ZERO:v;}private static boolean positive(BigDecimal v){return v!=null&&v.signum()>0;}private static String one(String v,List<String>a,String d){v=v==null?d:v.trim().toUpperCase();return a.contains(v)?v:d;}private static void decimal(PreparedStatement ps,int i,BigDecimal v)throws SQLException{if(v==null)ps.setNull(i,Types.NUMERIC);else ps.setBigDecimal(i,v);}
    @FunctionalInterface private interface Binder{void bind(PreparedStatement ps)throws SQLException;}
    public record State(List<Item>items,List<Material>materials,List<Preset>presets,List<Placement>placements,com.google.gson.JsonArray customCategories,List<CustomOrderQuickPicks.Definition> quickPicks,
                        java.util.Map<Long,List<CustomPrintType>> printTypes) {
        public State(List<Item> items, List<Material> materials, List<Preset> presets, List<Placement> placements,
                     com.google.gson.JsonArray categories, List<CustomOrderQuickPicks.Definition> quickPicks) {
            this(items, materials, presets, placements, categories, quickPicks, java.util.Map.of());
        }
        public List<CustomPrintType> methods(long itemId) {
            return printTypes == null ? List.of() : printTypes.getOrDefault(itemId, List.of());
        }
        public State(List<Item>items,List<Material>materials,List<Preset>presets,List<Placement>placements) {
            this(items,materials,presets,placements,new com.google.gson.JsonArray(),List.of());
        }
        public State(List<Item>items,List<Material>materials,List<Preset>presets,List<Placement>placements,com.google.gson.JsonArray categories) {
            this(items,materials,presets,placements,categories,List.of());
        }
    }
    public record Item(long itemId,String name,String size,String color,String sku,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String categoryName,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<Variant>variants,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,String createdAt,boolean archived,boolean isShirt,JsonObject shirtDesignerConfig,String shirtReadiness,boolean isSublimation,boolean isBusinessCards,boolean isLargeFormatPrinting,boolean isLaser,String customCategoryId,HeatingSettings heatingSettings,HeatingSettings[] heatingPresets){public Item(long itemId,String name,String size,String color,String sku,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String categoryName,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<Variant>variants,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,String createdAt,boolean archived,boolean isShirt,JsonObject shirtDesignerConfig,String shirtReadiness,boolean isSublimation,boolean isBusinessCards,boolean isLargeFormatPrinting,boolean isLaser){this(itemId,name,size,color,sku,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,categoryName,itemType,brand,sellInPos,extraBarcodes,variants,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,createdAt,archived,isShirt,shirtDesignerConfig,shirtReadiness,isSublimation,isBusinessCards,isLargeFormatPrinting,isLaser,null,null,null);}public Item(long itemId,String name,String size,String color,String sku,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String categoryName,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<Variant>variants,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,String createdAt,boolean archived,boolean isShirt,JsonObject shirtDesignerConfig,String shirtReadiness,boolean isSublimation){this(itemId,name,size,color,sku,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,categoryName,itemType,brand,sellInPos,extraBarcodes,variants,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,createdAt,archived,isShirt,shirtDesignerConfig,shirtReadiness,isSublimation,false,false,false);}public Item(long itemId,String name,String size,String color,String sku,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String categoryName,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<Variant>variants,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,String createdAt,boolean archived,boolean isShirt,JsonObject shirtDesignerConfig,String shirtReadiness){this(itemId,name,size,color,sku,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,categoryName,itemType,brand,sellInPos,extraBarcodes,variants,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,createdAt,archived,isShirt,shirtDesignerConfig,shirtReadiness,false);}public Item(long itemId,String name,String size,String color,String sku,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String categoryName,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<Variant>variants,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,String createdAt,boolean archived){this(itemId,name,size,color,sku,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,categoryName,itemType,brand,sellInPos,extraBarcodes,variants,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,createdAt,archived,false,new JsonObject(),"");}}
    public record Variant(long variantId,long itemId,String sku,String name,String size,String color,String brand,String barcode,String imageUrl,BigDecimal fixedPrice,BigDecimal quantity,BigDecimal reorderLevel,boolean active,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,Boolean templateUsesOrderArea,String createdAt){}
    public record Material(long materialId,String name,String description,boolean active,JsonObject availableColors){public Material(long id,String name,String description,boolean active){this(id,name,description,active,new JsonObject());}}public record Preset(long presetId,long materialId,String name,String pricingMode,BigDecimal price,boolean active,BigDecimal widthIn,BigDecimal heightIn){public Preset(long id,long material,String name,String mode,BigDecimal price,boolean active){this(id,material,name,mode,price,active,null,null);}}public record Placement(long placementId,String name,int sortOrder,boolean active){}
    public record ItemSave(Long itemId,String name,String size,String color,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,Boolean isShirt,JsonObject shirtDesignerConfig,Boolean isSublimation,Boolean isBusinessCards,Boolean isLargeFormatPrinting,Boolean isLaser,String customCategoryId,HeatingSettings heatingSettings,HeatingSettings[] heatingPresets){public ItemSave(Long itemId,String name,String size,String color,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,Boolean isShirt,JsonObject shirtDesignerConfig,Boolean isSublimation,Boolean isBusinessCards,Boolean isLargeFormatPrinting,Boolean isLaser){this(itemId,name,size,color,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,itemType,brand,sellInPos,extraBarcodes,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,isShirt,shirtDesignerConfig,isSublimation,isBusinessCards,isLargeFormatPrinting,isLaser,null,null,null);}public ItemSave(Long itemId,String name,String size,String color,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,Boolean isShirt,JsonObject shirtDesignerConfig,Boolean isSublimation){this(itemId,name,size,color,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,itemType,brand,sellInPos,extraBarcodes,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,isShirt,shirtDesignerConfig,isSublimation,null,null,null);}public ItemSave(Long itemId,String name,String size,String color,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea,Boolean isShirt,JsonObject shirtDesignerConfig){this(itemId,name,size,color,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,itemType,brand,sellInPos,extraBarcodes,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,isShirt,shirtDesignerConfig,null);}public ItemSave(Long itemId,String name,String size,String color,String barcode,String description,String imageUrl,String productType,String pricingType,BigDecimal fixedPrice,String areaPriceUnit,String dimensionUnit,BigDecimal maxWidth,BigDecimal maxLength,boolean hasVariants,BigDecimal quantity,BigDecimal reorderLevel,boolean active,Integer categoryId,String itemType,String brand,boolean sellInPos,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,boolean templateUsesOrderArea){this(itemId,name,size,color,barcode,description,imageUrl,productType,pricingType,fixedPrice,areaPriceUnit,dimensionUnit,maxWidth,maxLength,hasVariants,quantity,reorderLevel,active,categoryId,itemType,brand,sellInPos,extraBarcodes,additionalImageUrls,templateWidth,templateHeight,templateUnit,templateUsesOrderArea,null,null);}}
    public record VariantSave(Long variantId,Long itemId,String name,String size,String color,String brand,String barcode,String imageUrl,BigDecimal fixedPrice,BigDecimal quantity,BigDecimal reorderLevel,boolean active,List<String>extraBarcodes,List<String>additionalImageUrls,BigDecimal templateWidth,BigDecimal templateHeight,String templateUnit,Boolean templateUsesOrderArea){}public record MaterialSave(Long materialId,String name,String description,boolean active,JsonObject availableColors){public MaterialSave(Long id,String name,String description,boolean active){this(id,name,description,active,null);}}public record PresetSave(Long presetId,Long materialId,String name,String pricingMode,BigDecimal price,boolean active,BigDecimal widthIn,BigDecimal heightIn){public PresetSave(Long id,Long material,String name,String mode,BigDecimal price,boolean active){this(id,material,name,mode,price,active,null,null);}}public record PlacementSave(Long placementId,String name,int sortOrder,boolean active){}
}
