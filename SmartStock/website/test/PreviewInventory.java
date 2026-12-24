import com.google.gson.Gson;
import data.DatabaseConfig;
import data.DatabaseMode;
import services.LanApiClient;
import services.LanApiClient.CatalogProduct;
import services.LanApiClient.CrossStoreInventoryItem;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Optional local input for real-catalog-preview.mjs. Uses only the register's
 * existing, permission-checked LAN reads. Never starts a listener, signs in,
 * exports inventory tables, or passes asset references to the web process.
 */
public final class PreviewInventory {
    private static final Gson JSON = new Gson();
    private static final int ROSE_HALL = 2;
    private static final int PAGE_LIMIT = 500;
    private static final PrintWriter OUT = new PrintWriter(System.out, true, StandardCharsets.UTF_8);

    record Listing(int id, String sku, String name, String size, String color) {}
    record Shirt(int id, String name, Long onlyVariantId) {}
    record Request(boolean needRoseHall, boolean sharedStock, List<Listing> listings, List<Shirt> shirts) {}
    record SharedItem(int publicId, String sku, String name, String size, String color,
                      String availability, boolean noQuantity) {}
    record SharedStock(String capturedAt, List<SharedItem> products) {}
    record Product(int id, String sku, String name, String size, String description, String category,
                   String brand, String color, BigDecimal price, String availability, Integer publicPhoto) {}
    record Stock(String capturedAt, int unmatched, List<Product> products) {}

    private static String text(String s) { return Objects.toString(s, "").strip(); }

    private static boolean sameItem(CatalogProduct p, String name, String size) {
        return !text(name).isEmpty() && text(p.name()).equalsIgnoreCase(text(name))
                && text(p.size()).equalsIgnoreCase(text(size));
    }

    private static CatalogProduct match(CrossStoreInventoryItem row, Map<String, List<CatalogProduct>> bySku) {
        var matches = bySku.getOrDefault(text(row.sku()), List.of());
        if (matches.size() != 1) return null;
        var p = matches.get(0);
        return sameItem(p, row.productName(), row.size()) && p.price() != null && p.price().signum() > 0 ? p : null;
    }

    private static final class BranchInventory {
        final Map<Integer, CrossStoreInventoryItem> rows = new LinkedHashMap<>();
        long timestamp;

        boolean complete(String query) throws Exception {
            var result = LanApiClient.loadCrossStoreInventory(query, ROSE_HALL);
            var store = result.stores().stream().filter(s -> s.locationId() == ROSE_HALL
                    && "Rosehall".equalsIgnoreCase(text(s.name()).replace(" ", ""))).findFirst().orElseThrow();
            if (!"CURRENT".equals(store.status()) || store.refreshedAtEpochMillis() <= 0
                    || (timestamp != 0 && timestamp != store.refreshedAtEpochMillis())) {
                throw new IllegalStateException("Store Stock changed or is not current.");
            }
            timestamp = store.refreshedAtEpochMillis();
            for (var row : result.items()) {
                if (row.locationId() != ROSE_HALL || row.productId() <= 0
                        || row.cacheRefreshedAtEpochMillis() != timestamp) throw new IllegalStateException();
                rows.put(row.productId(), row);
            }
            return result.items().size() < PAGE_LIMIT;
        }

        String capturedAt() { return Instant.ofEpochMilli(timestamp).toString(); }
    }

    private static String sku(String value) { return text(value).toUpperCase(Locale.ROOT); }

    private static String availability(int quantity) {
        return quantity <= 0 ? "Out of Stock" : quantity <= 3 ? "Low Stock" : "In Stock";
    }

    // Keep the shared shop independent of photo presence and register prices.
    // Every search must cover its entire SKU group, including results after
    // the 500th name. Only a complete CURRENT result can default a shared
    // product without a quantity to zero available. A conflicting match cannot.
    private static SharedStock readSharedStock(List<Listing> listings) throws Exception {
        var inventory = new BranchInventory();
        if (!inventory.complete("")) {
            var groups = listings.stream().map(p -> sku(p.sku())).filter(s -> !s.isBlank()).distinct()
                    .collect(Collectors.groupingBy(s -> {
                        int i = s.lastIndexOf('-');
                        return i > 0 ? s.substring(i - 1, i + 1) : s;
                    }));
            for (var group : groups.entrySet()) {
                if (!inventory.complete(group.getKey())) {
                    for (String code : group.getValue()) {
                        if (!inventory.complete(code)) throw new IllegalStateException("Incomplete SKU search.");
                    }
                }
            }
        }
        var bySku = inventory.rows.values().stream().collect(Collectors.groupingBy(row -> sku(row.sku())));
        var local = LanApiClient.searchCatalog("", "INVENTORY").stream()
                .collect(Collectors.groupingBy(p -> sku(p.sku())));
        var items = new ArrayList<SharedItem>();
        for (var listing : listings) {
            String code = sku(listing.sku());
            var source = local.getOrDefault(code, List.of());
            var branch = bySku.getOrDefault(code, List.of());
            if (code.isEmpty() || source.size() != 1 || branch.size() > 1) continue;
            var p = source.get(0);
            if (p.productId() != listing.id() || !sameItem(p, listing.name(), listing.size())
                    || !text(p.color()).equalsIgnoreCase(text(listing.color()))) continue;
            int quantity = 0;
            if (!branch.isEmpty()) {
                var row = branch.get(0);
                if (!sameItem(p, row.productName(), row.size())) continue;
                quantity = row.quantityOnHand();
            }
            items.add(new SharedItem(listing.id(), listing.sku(), listing.name(), listing.size(),
                    listing.color(), availability(quantity), branch.isEmpty()));
        }
        return new SharedStock(inventory.capturedAt(), items);
    }

    private static Stock readStock(List<Listing> pictured, Map<String, String> images) throws Exception {
        var inventory = new BranchInventory();
        // The separate legacy photo preview shows only a selection of the branch range.
        for (String query : List.of("", "st", "su", "sw", "sy", "t", "u", "v", "w", "x", "y", "z",
                "a", "e", "i", "o", "s", "f", "n", "b", "c", "p", "r")) {
            if (inventory.complete(query) && query.isEmpty()) break;
        }
        var rows = inventory.rows;
        var bySku = LanApiClient.searchCatalog("", "INVENTORY").stream()
                .filter(p -> !text(p.sku()).isEmpty()).collect(Collectors.groupingBy(p -> text(p.sku())));
        Map<Integer, String> departments = new HashMap<>();
        for (var d : LanApiClient.loadInventoryLookups(null).departments()) departments.put(d.id(), d.name());
        var publicImages = pictured.stream().collect(Collectors.toMap(Listing::id, p -> p));
        var products = new ArrayList<Product>();
        for (var row : rows.values()) {
            CatalogProduct p = match(row, bySku);
            if (p == null) continue;
            // Numeric IDs are local. Only reuse a public photo after verifying
            // its identity against the shared catalogue AND the other store.
            var photo = publicImages.get(p.productId());
            Integer publicId = null;
            if (photo != null && text(p.sku()).equals(text(photo.sku())) && sameItem(p, photo.name(), photo.size())) {
                publicId = photo.id();
            } else if (asset(p.imageUrl())) {
                images.put("product/" + row.productId(), p.imageUrl());
            }
            String availability = availability(row.quantityOnHand());
            products.add(new Product(row.productId(), text(row.sku()), text(row.productName()), text(row.size()),
                    text(row.description()), departments.getOrDefault(p.categoryId(), "Other"),
                    text(p.brandName()), text(p.color()), p.price(), availability, publicId));
        }
        return new Stock(inventory.capturedAt(), rows.size() - products.size(), products);
    }

    private static boolean asset(String reference) {
        return reference != null && reference.startsWith("smartstock-asset:");
    }

    private static void collectShirts(List<Shirt> listings, Map<String, String> images) throws Exception {
        if (listings.isEmpty()) return;
        var allowed = listings.stream().collect(Collectors.toMap(Shirt::id, p -> p));
        for (var item : LanApiClient.loadCustomOrderItems()) {
            if (item.customItemId() == null) continue;
            int id = Math.toIntExact(item.customItemId());
            var listing = allowed.get(id);
            if (listing == null || !text(item.name()).equals(text(listing.name()))) continue;
            if (asset(item.imageUrl())) {
                images.put("shirt/" + id, item.imageUrl());
            } else if (listing.onlyVariantId() != null) {
                // A variant photo can represent the whole listing only if there
                // is a single published option and it matches this exact ID.
                for (var variant : LanApiClient.loadCustomOrderVariants(id)) {
                    if (listing.onlyVariantId().equals(variant.variantId()) && asset(variant.imageUrl())) {
                        images.put("shirt/" + id, variant.imageUrl());
                    }
                }
            }
        }
    }

    public static void main(String[] args) {
        try {
            var config = DatabaseConfig.load();
            if (config.mode() != DatabaseMode.CLIENT || !Integer.valueOf(1).equals(config.locationId())) {
                throw new IllegalStateException();
            }
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            Request request = JSON.fromJson(input.readLine(), Request.class);
            Map<String, String> images = new LinkedHashMap<>();
            if (request.needRoseHall()) {
                Object stock = request.sharedStock() ? readSharedStock(request.listings())
                        : readStock(request.listings(), images);
                OUT.println(JSON.toJson(Map.of("stock", stock)));
            }
            try {
                collectShirts(request.shirts(), images);
            } catch (Exception unavailable) {
                OUT.println("{\"shirtsUnavailable\":true}");
            }
            // Read each required asset once, one at a time. Only the approved
            // thumbnails cross the pipe. A missing photo never gets a substitute.
            for (var image : images.entrySet()) {
                try {
                    byte[] bytes = LanApiClient.downloadImageAsset(image.getValue());
                    if (bytes.length > 0 && bytes.length <= 8_000_000) {
                        OUT.println(JSON.toJson(Map.of("photo", image.getKey(), "data", Base64.getEncoder().encodeToString(bytes))));
                    }
                } catch (Exception unavailable) {
                    OUT.println("{\"imageUnavailable\":true}");
                }
                if (OUT.checkError()) return;
            }
            OUT.println("{\"done\":true}");
        } catch (Exception | LinkageError unavailable) {
            System.err.println("Preview inventory unavailable. Check the Skeldon client session and Store Stock sync.");
            System.exit(1);
        }
    }
}
