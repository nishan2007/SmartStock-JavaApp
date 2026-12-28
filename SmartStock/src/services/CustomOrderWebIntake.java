package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import data.DatabaseConfig;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.*;
import utils.CurrencyFormatter;
import utils.SecureFilePermissions;

import static services.ServerCustomOrderDataService.*;

/** Store-side catalog, quote and order creation for the approved Deckers Orders screen. */
final class CustomOrderWebIntake {
    private static final Gson JSON = LanJson.create();
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999");
    private static final int FILE_CHUNK_BYTES = 512 * 1024;
    static final int MAX_UNITS = 200;

    record CatalogItem(String source, long id, String name, String detail, Long matchedVariant) {}
    record Variant(long id, String label, String size, String color, BigDecimal price, Integer available) {}
    record PrintPreset(long printSizePresetId, String presetName, String pricingMode, BigDecimal fixedPrice,
                       BigDecimal widthIn, BigDecimal heightIn) {}
    record Product(int id, UUID group, String name, String sku, String size, String color,
                   BigDecimal price, Integer available, String variantLabel, String productType) {}
    record Addon(long materialId, Long presetId, int count, BigDecimal width, BigDecimal height,
                 BigDecimal customPrice, String placement, String color, String text) {}
    record Unit(String source, Long itemId, Long variantId, String quickVersion, String name,
                String size, String color, String brand, BigDecimal manualPrice,
                BigDecimal width, BigDecimal height, String orientation, List<Addon> addons,
                String itemNotes, List<Attachment> files) {}
    record Attachment(UUID id, String name, long size, UUID libraryId) {
        Attachment(UUID id,String name,long size){this(id,name,size,null);}
    }
    record Customer(Integer id, String name, String phone, String email, String address) {}
    record StoreExpense(String representativeName, String signaturePngBase64) {}
    record Draft(List<Unit> units, Customer customer, String dueDate, BigDecimal expectedTotal, String notes,
                 StoreExpense storeExpense) {}
    private record Quote(List<OrderLineRequest> lines, BigDecimal total) {}
    private record Base(String name, String variantName, String size, String color, String details,
                        String pricing, BigDecimal price, BigDecimal rate, BigDecimal width,
                        BigDecimal height, BigDecimal area, String dimensionUnit, String areaUnit,
                        Long item, Long variant, Integer product, CustomerSuppliedItem supplied,
                        CustomOrderQuickPicks.Quote quick) {}

    private CustomOrderWebIntake() {}

    static Object execute(Connection c, int user, String name, Set<String> permissions,
                          UUID browser, String key, JsonObject body) throws Exception {
        if (!permissions.contains("CREATE_CUSTOM_ORDER"))
            throw new SecurityException("Your role cannot create custom orders.");
        Integer store = DatabaseConfig.load().locationId();
        if (store == null) throw new IllegalStateException("The store server is not configured.");
        DeckersWorkspace.requireStoreAssignment(c, user, store);
        try {
            return switch (text(body, "action", 30)) {
                case "SEARCH" -> Map.of("items", search(c, store, text(body, "query", 150),
                        flag(body,"inventoryOnly"), flag(body,"scanned"), access(c,body)));
                case "VARIANTS" -> variants(c, store, body);
                case "PRINT" -> printCatalog(c, text(body, "materialId", 20));
                case "QUICK_PICKS" -> {
                    var filter=access(c,body);
                    yield Map.of("quickPicks", CustomOrderQuickPicks.options(c).stream()
                            .filter(option -> filter.quick(option.quote())).toList());
                }
                case "CHECK_ITEMS" -> checkItems(c,readDraft(body));
                case "CUSTOMERS" -> Map.of("customers", searchCustomers(c, text(body, "query", 150)));
                case "EXPENSE_ACCOUNT" -> {
                    requireExpensePermission(permissions);
                    yield Map.of("name", StockLedgerService.expenseAccountName(c, store));
                }
                case "QUOTE" -> quote(c, store, permissions, readDraft(body)).total();
                case "CUSTOMER_FILES" -> CustomerFiles.orderFiles(c,user,store,body);
                case "FILE_CHUNK" -> stageFileChunk(c, store, submissionScope(browser, store, user, key), body);
                case "CREATE" -> create(c, store, user, name, permissions, browser, key, body);
                default -> throw new IllegalArgumentException("Unknown custom order operation.");
            };
        } catch (com.google.gson.JsonParseException | IllegalArgumentException error) {
            throw new MobileDeviceService.Denied(400, "CUSTOM_ORDER_INVALID", error.getMessage());
        } catch (CustomerCreditHold.Rejected | CustomOrderCredit.DepositRequired error) {
            throw new MobileDeviceService.Denied(409, "CUSTOM_ORDER_CREDIT_HOLD", error.getMessage());
        } catch (SQLException error) {
            if (CustomerPhoneOwnership.isConflict(error))
                throw new MobileDeviceService.Denied(409, "CUSTOMER_PHONE_EXISTS", CustomerPhoneOwnership.MESSAGE);
            String message = error.getMessage();
            if ("SS001".equals(error.getSQLState()) || (message != null && message.startsWith("Insufficient")))
                throw new MobileDeviceService.Denied(409, "CUSTOM_ORDER_STOCK", "Stock changed. Review the quantities and try again.");
            if ("22023".equals(error.getSQLState())) throw new MobileDeviceService.Denied(400,"CUSTOM_ORDER_INVALID",message);
            throw error;
        }
    }

    private static ItemCustomerAccess.Filter access(Connection c,JsonObject body)throws SQLException {
        return ItemCustomerAccess.filter(c,JSON.fromJson(body.get("customerId"),Integer.class));
    }

    private static Integer account(Draft draft) {
        return draft.storeExpense()!=null || draft.customer()==null ? null : draft.customer().id();
    }

    private static List<Boolean> checkItems(Connection c,Draft draft)throws SQLException {
        var filter=ItemCustomerAccess.filter(c,account(draft));
        var result=new ArrayList<Boolean>();
        var picks=new HashMap<Long,Boolean>();
        if(draft.units().stream().anyMatch(u->"QUICK".equals(u.source())))
            for(var pick:CustomOrderQuickPicks.options(c))
                picks.put(pick.id(),pick.quote()!=null && filter.quick(pick.quote()));
        for(var unit:draft.units()) {
            result.add(switch(unit.source()) {
                case "INVENTORY" -> filter.product(positiveId(unit.itemId()));
                case "CATALOG" -> filter.custom(unit.itemId(),unit.variantId());
                case "QUICK" -> picks.getOrDefault(unit.itemId(),false);
                default -> true;
            });
        }
        return result;
    }

    private static Draft readDraft(JsonObject body) {
        Draft draft = JSON.fromJson(body.get("draft"), Draft.class);
        if (draft == null || draft.units() == null || draft.units().isEmpty() || draft.units().size() > MAX_UNITS)
            throw new IllegalArgumentException("Add between 1 and " + MAX_UNITS + " items.");
        return draft;
    }

    private static List<CatalogItem> search(Connection c, int location, String query, boolean inventoryOnly,
                                            boolean scanned, ItemCustomerAccess.Filter filter) throws SQLException {
        var found = new LinkedHashMap<String, CatalogItem>();
        try (var p = c.prepareStatement("""
                SELECT p.product_id,p.group_id,COALESCE(g.name,p.name),p.sku,p.size,p.color,
                       p.barcode=? OR EXISTS(SELECT 1 FROM product_barcodes b WHERE b.product_id=p.product_id AND b.barcode=?) AS specific
                  FROM products p LEFT JOIN product_groups g USING(group_id)
                 WHERE p.is_active AND (p.product_type IN ('SERVICE','NON_INVENTORY')
                   OR (COALESCE(p.product_type,'INVENTORY')='INVENTORY'
                       AND EXISTS(SELECT 1 FROM inventory i WHERE i.product_id=p.product_id AND i.location_id=?)))
                   AND (CASE WHEN ? THEN
                        p.barcode=? OR EXISTS(SELECT 1 FROM product_barcodes b WHERE b.product_id=p.product_id AND b.barcode=?)
                            OR g.barcode=? OR jsonb_exists(g.additional_barcodes,?)
                        ELSE concat_ws(' ',p.name,g.name,p.sku,p.barcode,g.barcode,p.size,p.color) ILIKE ?
                            OR jsonb_exists(g.additional_barcodes,?)
                            OR EXISTS(SELECT 1 FROM product_barcodes b WHERE b.product_id=p.product_id AND b.barcode=?) END)
                 ORDER BY specific DESC,lower(COALESCE(g.name,p.name)),p.product_id LIMIT 80
                """)) {
            p.setString(1,query); p.setString(2,query); p.setInt(3,location); p.setBoolean(4,scanned);
            for (int i=5;i<=8;i++) p.setString(i,query);
            p.setString(9,"%"+query+"%");
            p.setString(10,query);
            p.setString(11,query);
            try (var rows=p.executeQuery()) {
                while (rows.next()) {
                    long id=rows.getLong(1);
                    if (!filter.product(id)) continue;
                    Object group=rows.getObject(2);
                    found.putIfAbsent("inventory:"+(group==null?id:group), new CatalogItem("INVENTORY",id,
                            rows.getString(3),group==null?describe(rows.getString(5),rows.getString(6),rows.getString(4)):"Choose variants",
                            scanned && rows.getBoolean(7) ? id : null));
                }
            }
        }
        if (!inventoryOnly && !query.isBlank()) {
            var items = new HashMap<Long, CustomItemOption>();
            for (var item : listActiveItems(c)) if(filter.visible(item.customItemId(),item.hasVariants())) items.put(item.customItemId(),item);
            if (scanned) {
                var match=lookupCustomItem(c,query);
                if (match!=null && filter.custom(null,match.customVariantId()) && items.containsKey(match.customItemId())) {
                    var item=items.get(match.customItemId());
                    found.putIfAbsent("custom:"+item.customItemId(), new CatalogItem("CATALOG",item.customItemId(),
                            item.name(),describe(item.size(),item.color(),item.sku()),match.customVariantId()));
                }
            } else {
                for (var match:searchCustomItems(c,query)) {
                    var item=items.get(match.customItemId());
                    if (item!=null && filter.custom(null,match.customVariantId())) found.putIfAbsent("custom:"+item.customItemId(), new CatalogItem("CATALOG",item.customItemId(),
                            item.name(),describe(item.size(),item.color(),item.sku()),match.customVariantId()));
                }
            }
        }
        return found.values().stream().limit(50).toList();
    }

    private static Object variants(Connection c,int store,JsonObject body) throws SQLException {
        long id=Long.parseLong(text(body,"itemId",20));
        var filter=access(c,body);
        if ("INVENTORY".equals(text(body,"source",20))) {
            if(!filter.product(id)) throw ItemCustomerAccess.denied("inventory item");
            Product item=product(c,store,id,false);
            if (item.group()==null) return Map.of("variants",List.of(toVariant(item)));
            try (var p=c.prepareStatement(PRODUCT_SQL+" AND p.group_id=? ORDER BY p.size,p.color,p.product_id LIMIT 200")) {
                p.setInt(1,store);p.setObject(2,item.group());
                var variants=new ArrayList<Variant>();
                try (var rows=p.executeQuery()) { while(rows.next()) { var entry=readProduct(rows); if(filter.product(entry.id())) variants.add(toVariant(entry)); } }
                return Map.of("variants",variants);
            }
        }
        var item=customItem(c,id);
        if(!filter.visible(id,item.hasVariants())) throw ItemCustomerAccess.denied("custom item");
        return Map.of("item",item,"variants",listActiveVariants(c,id).stream().filter(v->filter.custom(id,v.variantId())).map(v->new Variant(v.variantId(),
                describe(v.name(),v.effectiveSize(),v.effectiveColor()),v.effectiveSize(),v.effectiveColor(),
                v.fixedPrice()==null?item.fixedPrice():v.fixedPrice(),null)).toList());
    }

    private static final String PRODUCT_SQL="""
            SELECT p.product_id,p.group_id,p.name,p.sku,p.size,p.color,p.price,
                   CASE WHEN COALESCE(p.product_type,'INVENTORY')='INVENTORY' THEN i.quantity_on_hand END,
                   COALESCE((SELECT string_agg(value,' · ' ORDER BY key)
                        FROM jsonb_each_text(COALESCE(p.variant_options,'{}'::jsonb))),''),COALESCE(p.product_type,'INVENTORY')
              FROM products p LEFT JOIN inventory i ON i.product_id=p.product_id AND i.location_id=?
             WHERE p.is_active AND (p.product_type IN ('SERVICE','NON_INVENTORY')
                 OR (COALESCE(p.product_type,'INVENTORY')='INVENTORY' AND i.product_id IS NOT NULL))
            """;

    private static Product product(Connection c,int store,long id,boolean lock) throws SQLException {
        try (var p=c.prepareStatement(PRODUCT_SQL+" AND p.product_id=?"+(lock?" FOR SHARE OF p":""))) {
            p.setInt(1,store);p.setLong(2,id);
            try(var rows=p.executeQuery()) {
                if(!rows.next()) throw new IllegalArgumentException("That inventory item is unavailable at this store.");
                return readProduct(rows);
            }
        }
    }

    private static Product readProduct(ResultSet r)throws SQLException {
        return new Product(r.getInt(1),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getString(5),
                r.getString(6),r.getBigDecimal(7),r.getObject(8,Integer.class),r.getString(9),r.getString(10));
    }
    private static Variant toVariant(Product p) {
        String label=p.variantLabel().isBlank()?describe(p.size(),p.color()):p.variantLabel();
        return new Variant(p.id(),label.isBlank()?p.name():label,p.size(),p.color(),p.price(),p.available());
    }

    private static Object printCatalog(Connection c,String materialId) throws SQLException {
        var materials=listActivePrintMaterials(c);
        var result=new LinkedHashMap<String,Object>();
        result.put("materials",materials);
        result.put("placements",listActiveDesignPlacements(c));
        if(!materialId.isBlank()) {
            long id=Long.parseLong(materialId);
            if(materials.stream().anyMatch(m->m.printMaterialId()==id)) {
                var presets=new ArrayList<PrintPreset>();
                try(var p=c.prepareStatement("""
                        SELECT print_size_preset_id,preset_name,pricing_mode,fixed_price,guide_width_in,guide_height_in
                        FROM custom_order_print_size_presets WHERE print_material_id=? AND is_active ORDER BY preset_name
                        """)) {
                    p.setLong(1,id);
                    try(var rows=p.executeQuery()) {while(rows.next()) presets.add(new PrintPreset(rows.getLong(1),rows.getString(2),
                            rows.getString(3),rows.getBigDecimal(4),rows.getBigDecimal(5),rows.getBigDecimal(6)));}
                }
                result.put("presets",presets);
            }
        }
        return result;
    }

    private static Quote quote(Connection c,int store,Set<String> permissions,Draft draft) throws SQLException {
        var lines=new ArrayList<OrderLineRequest>();
        var bases=new HashMap<Unit,Base>();
        var charges=new HashMap<Addon,PrintAddonRequest>();
        BigDecimal total=ZERO;
        for(Unit unit:draft.units()) {
            if(unit==null)throw new IllegalArgumentException("An order item is missing.");
            var key=new Unit(unit.source(),unit.itemId(),unit.variantId(),unit.quickVersion(),unit.name(),unit.size(),
                    unit.color(),unit.brand(),unit.manualPrice(),unit.width(),unit.height(),unit.orientation(),null,null,null);
            Base base=bases.get(key);
            if(base==null) {base=base(c,store,permissions,unit);bases.put(key,base);}
            List<PrintAddonRequest> print=addons(c,unit,charges);
            if(base.supplied()!=null && print.isEmpty())
                throw new IllegalArgumentException("Add at least one print add-on to a customer item.");
            if(base.quick()!=null && base.quick().prints().stream().anyMatch(p->print.stream()
                    .noneMatch(a->Objects.equals(a.printSizePresetId(),p.presetId()))))
                throw new IllegalArgumentException("Keep the included Quick Pick print presets.");
            BigDecimal charge=print.stream().map(PrintAddonRequest::printCharge).reduce(ZERO,BigDecimal::add);
            BigDecimal unitTotal=CurrencyFormatter.normalize(base.price().add(charge));
            total=total.add(unitTotal);
            lines.add(new OrderLineRequest(base.item(),base.variant(),base.name(),base.variantName(),base.pricing(),
                    unitTotal,base.details(),clean(unit.itemNotes(),1000),base.width(),base.height(),base.dimensionUnit(),base.area(),
                    base.areaUnit(),base.rate(),base.price(),null,null,null,null,charge,
                    print.stream().mapToInt(PrintAddonRequest::printLineCount).sum(),unitTotal,ZERO,ZERO,
                    null,null,null,ZERO,base.rate(),null,null,null,null,print,null,null,
                    base.size(),base.color(),base.supplied(),base.product(),base.quick()));
        }
        boolean round=false;
        try(var p=c.prepareStatement("SELECT COALESCE(round_custom_orders_to_nearest_twenty,TRUE) FROM company_customization WHERE location_id=?")) {
            p.setInt(1,store);try(var r=p.executeQuery()){if(r.next())round=r.getBoolean(1);}
        }
        total=CurrencyFormatter.customOrderTotal(total,round);
        ItemCustomerAccess.checkLines(c,account(draft),lines);
        return new Quote(List.copyOf(lines),amount(total,"order total",false));
    }

    private static Base base(Connection c,int store,Set<String> permissions,Unit unit) throws SQLException {
        String source=clean(unit.source(),20);
        return switch(source) {
            case "INVENTORY" -> {
                var p=product(c,store,positiveId(unit.itemId()),true);
                var price=amount(p.price(),"inventory price",false);
                yield fixed(p.name(),p.variantLabel(),p.size(),p.color(),p.productType().equals("INVENTORY") ? "Inventory item | SKU: "+p.sku() : "Catalog item | SKU: "+p.sku(),price,p.id(),null,null);
            }
            case "CATALOG" -> catalogBase(c,unit);
            case "QUICK" -> {
                var version=required(unit.quickVersion(),100,"Quick Pick version");
                var quick=CustomOrderQuickPicks.verify(c,new CustomOrderQuickPicks.Quote(positiveId(unit.itemId()),"",List.of(),List.of(),version,1));
                yield fixed(quick.name(),null,null,null,quick.lineSummary(),quick.base(),null,null,quick);
            }
            case "SUPPLIED" -> {
                var item=new CustomerSuppliedItem(required(unit.name(),150,"item type"),clean(unit.color(),100),
                        clean(unit.size(),100),clean(unit.brand(),100));
                yield fixed(item.name(),null,item.size(),item.color(),item.details(),ZERO,null,item,null);
            }
            case "MANUAL" -> {
                requireManual(permissions);
                yield fixed(required(unit.name(),200,"item description"),null,clean(unit.size(),100),
                        clean(unit.color(),100),"Manual entry",amount(unit.manualPrice(),"base price",false),null,null,null);
            }
            default -> throw new IllegalArgumentException("Choose a valid item source.");
        };
    }

    private static Base fixed(String name,String variant,String size,String color,String details,BigDecimal price,
                              Integer product,CustomerSuppliedItem supplied,CustomOrderQuickPicks.Quote quick) {
        return new Base(name,variant,size,color,details,"FIXED",price,price,null,null,null,null,null,null,null,product,supplied,quick);
    }

    private static Base catalogBase(Connection c,Unit unit)throws SQLException {
        long id=positiveId(unit.itemId());
        lock(c,"SELECT 1 FROM custom_order_items WHERE custom_item_id=? AND is_active AND NOT is_archived FOR SHARE",id);
        var item=customItem(c,id);
        VariantOption variant=null;
        if(item.hasVariants()) {
            long variantId=positiveId(unit.variantId());
            lock(c,"SELECT 1 FROM custom_order_item_variants WHERE custom_variant_id=? AND is_active FOR SHARE",variantId);
            variant=listActiveVariants(c,id).stream().filter(v->v.variantId()==variantId).findFirst()
                    .orElseThrow(()->new IllegalArgumentException("The selected size or variant is unavailable."));
        } else if(unit.variantId()!=null) throw new IllegalArgumentException("This item has no variants.");
        String size=variant==null?item.size():variant.effectiveSize();
        String color=variant==null?item.color():variant.effectiveColor();
        String variantName=variant==null?null:variant.name();
        if("AREA".equals(item.pricingType())) {
            BigDecimal w=amount(unit.width(),"width",true), h=amount(unit.height(),"length",true);
            String orientation=required(unit.orientation(),20,"orientation");
            if(!Set.of("Portrait","Landscape").contains(orientation))throw new IllegalArgumentException("Choose a design orientation.");
            if((item.maxWidth()!=null&&item.maxWidth().signum()>0&&w.compareTo(item.maxWidth())>0)
                    ||(item.maxLength()!=null&&item.maxLength().signum()>0&&h.compareTo(item.maxLength())>0))
                throw new IllegalArgumentException("The design exceeds the catalog dimensions.");
            BigDecimal rate=amount(item.areaPrice(),"area price",false);
            BigDecimal area=CustomOrderAreaPricing.billableArea(w,h,item.maxWidth(),item.dimensionUnit(),item.areaPriceUnit());
            BigDecimal price=area.multiply(rate).setScale(2,RoundingMode.HALF_UP);
            return new Base(item.name(),variantName,size,color,"Orientation: "+orientation,"AREA",price,rate,w,h,area,
                    item.dimensionUnit(),item.areaPriceUnit(),id,unit.variantId(),null,null,null);
        }
        BigDecimal price=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():item.fixedPrice();
        if(price==null) price=amount(unit.manualPrice(),"item price",false);
        return new Base(item.name(),variantName,size,color,"",item.pricingType(),price,price,null,null,null,
                null,null,id,unit.variantId(),null,null,null);
    }

    private static CustomItemOption customItem(Connection c,long id)throws SQLException {
        return listActiveItems(c).stream().filter(item->item.customItemId()==id).findFirst()
                .orElseThrow(()->new IllegalArgumentException("The selected custom catalog item is unavailable."));
    }

    private static List<PrintAddonRequest> addons(Connection c,Unit unit,Map<Addon,PrintAddonRequest> charges)throws SQLException {
        var result=new ArrayList<PrintAddonRequest>();
        if(unit.addons()==null)return result;
        if(unit.addons().size()>20)throw new IllegalArgumentException("Use at most 20 print add-ons per item.");
        for(var addon:unit.addons()) {
            if(addon==null)throw new IllegalArgumentException("A print add-on is missing.");
            var key=new Addon(addon.materialId(),addon.presetId(),addon.count(),addon.width(),addon.height(),
                    addon.customPrice(),addon.placement(),addon.color(),null);
            var priced=charges.get(key);
            if(priced==null){priced=priceAddon(c,key);charges.put(key,priced);}
            result.add(new PrintAddonRequest(priced.printMaterialId(),priced.materialName(),priced.printSizePresetId(),
                    priced.printSizeName(),priced.pricingMode(),describe(priced.printDescription(),label("Text",clean(addon.text(),500))),
                    priced.printLineCount(),priced.printCharge()));
        }
        return List.copyOf(result);
    }

    private static PrintAddonRequest priceAddon(Connection c,Addon addon)throws SQLException {
        String material;
        try(var p=c.prepareStatement("SELECT material_name FROM custom_order_print_materials WHERE print_material_id=? AND is_active FOR SHARE")) {
            p.setLong(1,addon.materialId());
            try(var r=p.executeQuery()) {
                if(!r.next())throw new IllegalArgumentException("A print material is no longer active.");
                material=r.getString(1);
            }
        }
        String size,mode;
        int count;
        BigDecimal price;
        if(addon.presetId()!=null) {
            lock(c,"SELECT 1 FROM custom_order_print_size_presets WHERE print_size_preset_id=? AND is_active FOR SHARE",addon.presetId());
            var preset=listActivePrintSizePresets(c,addon.materialId()).stream()
                    .filter(p->p.printSizePresetId().equals(addon.presetId())).findFirst()
                    .orElseThrow(()->new IllegalArgumentException("The print size is unavailable for that material."));
            mode=preset.pricingMode();size=preset.presetName();
            count="PER_LINE".equals(mode)?addon.count():1;
            if(count<1||count>100)throw new IllegalArgumentException("Enter between 1 and 100 print lines.");
            price=amount(preset.fixedPrice(),"preset price",false).multiply(BigDecimal.valueOf(count));
        } else {
            mode="FIXED_PRESET";count=1;
            size=amount(addon.width(),"print width",true).stripTrailingZeros().toPlainString()+" × "
                    +amount(addon.height(),"print height",true).stripTrailingZeros().toPlainString()+" in";
            price=amount(addon.customPrice(),"custom print price",false);
        }
        String description=describe(clean(addon.placement(),120),label("Colour",clean(addon.color(),120)));
        return new PrintAddonRequest(addon.materialId(),material,addon.presetId(),size,mode,description,count,price);
    }

    private static Object create(Connection c,int store,int user,String name,Set<String> permissions,
                                 UUID browser,String key,JsonObject body)throws Exception {
        Draft draft=readDraft(body);
        boolean expense=draft.storeExpense()!=null;
        if(expense) requireExpensePermission(permissions);
        String scope=submissionScope(browser,store,user,key);
        String scopedKey=UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8)).toString();
        UUID auditDevice=MobileItemWebServer.mobileDeviceId(c,store);
        var prior=LanApiServer.loadWorkspaceIdempotentResult(c,auditDevice,scopedKey,"deckers.orders.create.v1",
                LanSecurity.sha256(body.toString()));
        if(prior!=null)return prior;
        Quote quote=quote(c,store,permissions,draft);
        if(draft.expectedTotal()==null||draft.expectedTotal().compareTo(quote.total())!=0)
            throw new MobileDeviceService.Denied(409,"ORDER_PRICE_CHANGED","Catalog prices changed. Review the new order total before placing the order.");
        LocalDate due;
        try {due=LocalDate.parse(required(draft.dueDate(),10,"due date"));}
        catch(java.time.DateTimeException error){throw new IllegalArgumentException("Choose a valid due date.");}
        CustomOrderStoreExpense.Authorization authorization = expense ? authorizeExpense(draft) : null;
        var customer=expense
                ? new CustomerOption(null, StockLedgerService.expenseAccountName(c,store),"","","")
                : customer(c,draft.customer());
        BigDecimal balance=expense ? ZERO : quote.total();
        String storeName;
        try(var p=c.prepareStatement("SELECT name FROM locations WHERE location_id=?")) {
            p.setInt(1,store);try(var r=p.executeQuery()){if(!r.next())throw new IllegalStateException("Store is not configured.");storeName=r.getString(1);}
        }
        var request=new OrderSaveRequest(customer,customer.name(),customer.phone(),due,quote.total(),ZERO,balance,
                expense ? CustomOrderStoreExpense.METHOD : null,expense ? authorization.representative() : null,
                balance.signum()==0?"PAID":"UNPAID",user,name,store,storeName,
                auditDevice.toString(),"Deckers Orders",ZERO,null,null,null,clean(draft.notes(),1000),
                quote.lines(),null,null,false,ZERO,ZERO,"FINAL",null,null);
        String number;
        ServerRequestIdentity.bind(user,store,storeName,name,auditDevice.toString(),"Deckers Orders");
        try {number=saveWebOrder(c,request,authorization);}
        finally {ServerRequestIdentity.clear();}
        attachFiles(c,store,user,scope,number,draft.units(),customer.customerId());
        Map<String,Object> result=Map.of("orderNumber",number,"total",quote.total(),"amountPaid",ZERO,"balanceDue",balance);
        LanApiServer.completeIdempotency(c,auditDevice,scopedKey,result);
        return result;
    }

    private static void requireExpensePermission(Set<String> permissions) throws MobileDeviceService.Denied {
        if (!permissions.contains("RECORD_STOCK_EXPENSE"))
            throw new MobileDeviceService.Denied(403,"ACCESS_DENIED","Your role cannot charge orders to the store expense account.");
    }

    private static CustomOrderStoreExpense.Authorization authorizeExpense(Draft draft) throws Exception {
        if (draft.customer()!=null)
            throw new IllegalArgumentException("Select either the store expense account or a customer account.");
        var expense=draft.storeExpense();
        String representative=required(expense.representativeName(),200,"representative name");
        try {
            return new CustomOrderStoreExpense.Authorization(representative,
                    StockLedgerService.validateSignature(expense.signaturePngBase64()));
        } catch (LanInventoryService.RuleViolation error) {
            throw new IllegalArgumentException(error.getMessage(),error);
        } catch (IOException error) {
            throw new IllegalArgumentException("Invalid signature image.",error);
        }
    }

    private static String submissionScope(UUID browser,int store,int user,String key) {
        if(key==null||!UUID.fromString(key).toString().equals(key))
            throw new IllegalArgumentException("A valid order retry key is required.");
        return "deckers-order:"+browser+":"+store+":"+user+":"+key;
    }

    private static Path stagedFile(String scope,UUID id)throws IOException {
        // Unclaimed files in the private staging directory expire through media maintenance.
        return CustomOrderMediaService.stagingPath(UUID.nameUUIDFromBytes(
                (scope+":file:"+id).getBytes(StandardCharsets.UTF_8)));
    }

    private static void lockFiles(Connection c,String scope)throws SQLException {
        try(var p=c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")) {
            p.setString(1,scope+":files");p.execute();
        }
    }

    private static Map<String,Long> stageFileChunk(Connection c,int store,String scope,JsonObject body)throws Exception {
        UUID id=UUID.fromString(text(body,"id",36));
        long offset=Long.parseLong(text(body,"offset",20));
        byte[] bytes=Base64.getDecoder().decode(text(body,"bytes",(FILE_CHUNK_BYTES+2)/3*4));
        long limit=CustomOrderMediaService.limit(c,store);
        if(bytes.length==0||bytes.length>FILE_CHUNK_BYTES||offset<0||offset%FILE_CHUNK_BYTES!=0)
            throw new IllegalArgumentException("Invalid attachment chunk.");
        if(offset>limit-bytes.length)throw new IllegalArgumentException("This file exceeds the company size limit.");
        lockFiles(c,scope);
        Path staged=stagedFile(scope,id);
        try(var file=FileChannel.open(staged,StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE)) {
            long size=file.size();
            if(size==0)SecureFilePermissions.restrictFileToOwner(staged);
            if(offset>size)throw new IllegalArgumentException("The attachment upload is out of sequence.");
            if(offset<size) {
                var existing=ByteBuffer.allocate(bytes.length);
                file.position(offset);
                while(existing.hasRemaining()&&file.read(existing)>0) { }
                if(existing.hasRemaining()||!Arrays.equals(bytes,existing.array()))
                    throw new IllegalArgumentException("The attachment changed while uploading.");
                return Map.of("received",offset+bytes.length);
            }
            try {
                var chunk=ByteBuffer.wrap(bytes);
                file.position(offset);
                while(chunk.hasRemaining())file.write(chunk);
                file.force(true);
            } catch(IOException error) {
                file.truncate(offset);
                throw error;
            }
            return Map.of("received",offset+bytes.length);
        }
    }

    private static void attachFiles(Connection c,int store,int user,String scope,String number,List<Unit> units,Integer customerId)throws Exception {
        if(units.stream().noneMatch(unit->unit.files()!=null&&!unit.files().isEmpty()))return;
        lockFiles(c,scope);
        var ids=new HashSet<UUID>();
        try(var p=c.prepareStatement("""
                SELECT o.custom_order_id,l.custom_order_line_id,l.sort_order FROM custom_orders o
                JOIN custom_order_lines l USING(custom_order_id) WHERE o.order_number=? AND o.location_id=?
                ORDER BY l.sort_order
                """)) {
            p.setString(1,number);p.setInt(2,store);
            try(var rows=p.executeQuery()) {
                for(int i=0;i<units.size();i++) {
                    if(!rows.next()||rows.getInt(3)!=i+1)throw new SQLException("The created order lines could not be matched to their files.");
                    List<Attachment> files=units.get(i).files();
                    if(files==null)continue;
                    if(files.size()>15)throw new IllegalArgumentException("Choose up to 15 files for an item.");
                    for(Attachment file:files) {
                        if(file==null||file.id()==null||file.size()<=0||!ids.add(file.id()))
                            throw new IllegalArgumentException("Invalid item attachment.");
                        String filename=required(file.name(),180,"filename");
                        if(file.libraryId()!=null){
                            if(customerId==null)throw new IllegalArgumentException("Select a saved customer.");
                            Path staged=java.nio.file.Files.createTempFile("order-original-", ".tmp");
                            try{
                                CustomerFiles.copyForOrder(c,customerId,user,store,file.libraryId(),filename,file.size(),staged);
                                CustomOrderMediaService.attachStagedFile(c,rows.getLong(1),rows.getLong(2),store,filename,file.size(),user,staged);
                            }finally{java.nio.file.Files.deleteIfExists(staged);}
                            continue;
                        }
                        CustomOrderMediaService.attachStagedFile(c,rows.getLong(1),rows.getLong(2),store,filename,
                                file.size(),user,stagedFile(scope,file.id()));
                    }
                }
            }
        }
    }

    private static CustomerOption customer(Connection c,Customer draft)throws SQLException {
        if(draft==null)throw new IllegalArgumentException("Select or create a customer account.");
        if(draft.id()!=null) {
            try(var p=c.prepareStatement("""
                    SELECT name,phone FROM customer_accounts
                    WHERE customer_id=? AND is_active AND internal_expense_location_id IS NULL FOR UPDATE
                    """)) {
                p.setInt(1,draft.id());
                try(var r=p.executeQuery()) {
                    if(!r.next())throw new IllegalArgumentException("That customer account is no longer active.");
                    String phone=clean(r.getString(2),100);
                    if(phone.isBlank())phone=required(draft.phone(),100,"customer phone");
                    return new CustomerOption(draft.id(),r.getString(1),phone,"","");
                }
            }
        }
        String name=required(draft.name(),200,"customer name");
        String phone=utils.CustomerPhoneNumber.normalize(required(draft.phone(),100,"customer phone"));
        String email=clean(draft.email(),200),address=clean(draft.address(),300);
        if(!email.isBlank()&&!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
            throw new IllegalArgumentException("Enter a valid customer email.");
        int id=resolveOrderCustomerId(c,null,name,phone);
        try(var p=c.prepareStatement("UPDATE customer_accounts SET email=NULLIF(?,''),account_notes=NULLIF(?,'') WHERE customer_id=?")) {
            p.setString(1,email);p.setString(2,label("Address",address));p.setInt(3,id);p.executeUpdate();
        }
        return new CustomerOption(id,name,phone,"",email);
    }

    private static void lock(Connection c,String sql,long id)throws SQLException {
        try(var p=c.prepareStatement(sql)) {
            p.setLong(1,id);try(var r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("A selected catalog option is no longer available.");}
        }
    }
    private static void requireManual(Set<String> permissions) {
        if(!permissions.contains("MANUAL_CUSTOM_ORDER_ENTRY"))
            throw new SecurityException("Your role cannot enter manual items or prices.");
    }
    private static long positiveId(Long value) {
        if(value==null||value<1)throw new IllegalArgumentException("Select a catalog item or variant.");
        return value;
    }
    private static BigDecimal amount(BigDecimal value,String label,boolean positive) {
        if(value==null||value.scale()>6||value.scale()<-10||value.signum()<(positive?1:0)||value.compareTo(MAX_AMOUNT)>0)
            throw new IllegalArgumentException("Enter a valid "+label+".");
        return value;
    }
    private static String text(JsonObject b,String field,int max) {
        return b.has(field)&&!b.get(field).isJsonNull()?clean(b.get(field).getAsString(),max):"";
    }
    private static boolean flag(JsonObject b,String field) {
        return b.has(field)&&b.get(field).isJsonPrimitive()&&b.getAsJsonPrimitive(field).isBoolean()&&b.get(field).getAsBoolean();
    }
    private static String clean(String value,int max) {
        String clean=value==null?"":value.strip();
        if(clean.length()>max||clean.codePoints().anyMatch(n->Character.isISOControl(n)&&n!='\n'&&n!='\t'))
            throw new IllegalArgumentException("A field exceeds its limit or contains invalid characters.");
        return clean;
    }
    private static String required(String value,int max,String label) {
        String clean=clean(value,max);
        if(clean.isBlank())throw new IllegalArgumentException("Enter a "+label+".");
        return clean;
    }
    private static String label(String label,String value){return value.isBlank()?"":label+": "+value;}
    private static String describe(String... values) {
        return String.join(" | ",Arrays.stream(values).filter(v->v!=null&&!v.isBlank()).distinct().toList());
    }
}
