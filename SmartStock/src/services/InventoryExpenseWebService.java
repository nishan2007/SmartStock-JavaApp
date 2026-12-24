package services;

import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/** The approved iPhone workspace adapter for the store's noncash stock ledger. */
final class InventoryExpenseWebService {
    private InventoryExpenseWebService() { }

    static Object execute(Connection c, int store, int user, String name, UUID device,
                          String route, JsonObject body, String retryKey) throws Exception {
        DeckersWorkspace.requireStoreAssignment(c,user,store);
        if (integer(body,"storeId") != store)
            throw new MobileDeviceService.Denied(409,"WRONG_STORE_SERVER","The connected server does not match the transaction store.");
        try {
            LanInventoryService.requirePermission(c,user,"RECORD_STOCK_EXPENSE");
            return switch (route) {
                case "inventory-expense/search" -> search(c,store,user,body);
                case "inventory-expense/photo" -> photo(c,body);
                case "inventory-expense/post" -> StockLedgerService.postFromWorkspace(c,body,device,user,name,store,
                        entryId(device,user,store,retryKey));
                default -> throw new MobileDeviceService.Denied(404,"NOT_FOUND","Unknown inventory expense operation.");
            };
        } catch (LanInventoryService.RuleViolation error) {
            throw new MobileDeviceService.Denied(error.status(),error.code(),error.safeMessage());
        } catch (IllegalArgumentException | IllegalStateException | IOException error) {
            throw invalid("Check the inventory expense details and signature.");
        }
    }

    private static Object search(Connection c, int store, int user, JsonObject body) throws Exception {
        String query=body.has("query") && body.get("query").isJsonPrimitive()
                ? body.get("query").getAsString().strip() : "";
        if (query.length()>300 || query.codePoints().anyMatch(Character::isISOControl))
            throw invalid("Enter a valid item name, SKU, or barcode.");
        boolean scanned=body.has("scanned") && body.get("scanned").getAsBoolean();
        var items=LanInventoryService.receivingSearch(c,query,user,store,scanned).stream().map(item ->
                Map.of("itemType",switch (item.get("itemType").toString()) {
                    case "Product" -> "PRODUCT";
                    case "Custom Item" -> "CUSTOM_ITEM";
                    case "Custom Variant" -> "CUSTOM_VARIANT";
                    default -> throw new IllegalStateException("Unsupported stock type.");
                },"itemId",item.get("itemId"),"name",item.get("name"),"code",item.get("code"),
                        "stock",item.get("quantityOnHand"),"hasPhoto",!item.get("imageUrl").toString().isBlank())).toList();
        return Map.of("items",items,"confirmScan",BarcodeNormalizer.reusedLabel(query));
    }

    private static Object photo(Connection c, JsonObject body) throws Exception {
        int item=integer(body,"itemId");
        String type=body.has("itemType") ? body.get("itemType").getAsString() : "";
        String sql=switch (type) {
            case "PRODUCT" -> "SELECT image_url FROM products WHERE product_id=? AND is_active";
            case "CUSTOM_ITEM" -> "SELECT image_url FROM custom_order_items WHERE custom_item_id=? AND is_active AND NOT is_archived";
            case "CUSTOM_VARIANT" -> """
                SELECT COALESCE(NULLIF(v.image_url,''),i.image_url)
                FROM custom_order_item_variants v JOIN custom_order_items i USING(custom_item_id)
                WHERE v.custom_variant_id=? AND v.is_active AND i.is_active AND NOT i.is_archived
                """;
            default -> throw invalid("Choose a valid inventory item.");
        };
        try (var p=c.prepareStatement(sql)) {
            p.setInt(1,item);
            try (var r=p.executeQuery()) {
                return Map.of("photo",r.next() ? thumbnail(c,r.getString(1),type) : "");
            }
        }
    }

    private static String thumbnail(Connection c, String reference, String type) {
        if (reference==null || reference.isBlank()) return "";
        try {
            var manifest=ServerImageAssetService.storefrontManifest(c,reference,type);
            if (manifest==null && "CUSTOM_VARIANT".equals(type))
                manifest=ServerImageAssetService.storefrontManifest(c,reference,"CUSTOM_ITEM");
            if (manifest==null) return "";
            var asset=ServerImageAssetService.loadStorefrontSnapshot(manifest);
            var original=javax.imageio.ImageIO.read(new ByteArrayInputStream(asset.bytes()));
            if (original==null) return "";
            var image=EmployeePhotoFraming.avatar(original,160,false,false);
            var bytes=new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image,"jpg",bytes);
            return "data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (Exception unavailable) {
            return "";
        }
    }

    private static UUID entryId(UUID device, int user, int store, String header) throws MobileDeviceService.Denied {
        try {
            UUID key=UUID.fromString(header);
            if (!key.toString().equals(header)) throw new IllegalArgumentException();
            String scoped="deckers-inventory-expense:"+device+":"+user+":"+store+":"+key;
            return UUID.nameUUIDFromBytes(scoped.getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | NullPointerException error) {
            throw invalid("A valid inventory expense retry key is required.");
        }
    }

    private static int integer(JsonObject body, String field) throws MobileDeviceService.Denied {
        try {return Integer.parseInt(body.get(field).getAsString());}
        catch (RuntimeException error) {throw invalid("Choose a valid transaction store and item.");}
    }

    private static MobileDeviceService.Denied invalid(String message) {
        return new MobileDeviceService.Denied(400,"VALIDATION_ERROR",message);
    }
}
