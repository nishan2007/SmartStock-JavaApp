package services;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static services.StorefrontService.rows;
import static services.StorefrontService.text;

/**
 * A public listing at one store can have stock at another without being
 * orderable there. Resolve only trusted, recently synchronized listings.
 * No customer-supplied product identifiers are used to look up stock.
 */
final class StorefrontBranchStock {
    private static final String PEERS = """
            FROM storefront.snapshots s
            WHERE s.location_id <> ? AND s.payload->>'locationId'=s.location_id::text
              AND s.payload->'settings'->>'currency'=?
              AND s.captured_at BETWEEN now()-interval '15 minutes' AND now()+interval '1 minute'
            """;
    // Use an opaque, stable catalogue identity in the server-to-server snapshot.
    // A location's integer product number alone does not identify a product.
    private static final String KEY_SQL =
            "encode(sha256(convert_to('storefront-product:'||%s::text,'UTF8')),'hex')";
    static final String PRODUCT_KEY_SQL = KEY_SQL.formatted("p.catalog_uid");
    private static final String SOURCE_KEY_SQL = KEY_SQL.formatted("a.source_uid");
    private static final String IN = "In Stock", OUT = "Out of Stock";
    private int cachedStore;
    private String cachedCurrency;
    private long expires;
    private JsonObject cached;

    // Instance scoped, so no state survives changing store server profiles.
    synchronized void attach(Connection c, int store, JsonObject catalog) {
        String currency = text(catalog.getAsJsonObject("settings"), "currency");
        if (currency.isBlank()) return;
        long now = System.nanoTime();
        if (cached == null || store != cachedStore || !currency.equals(cachedCurrency) || now - expires >= 0) {
            try {
                cached = read(c, store, currency);
            } catch (SQLException | RuntimeException unavailable) {
                // An optional stock check must not take the local shop offline.
                cached = new JsonObject();
                System.err.println("Storefront branch stock unavailable (" + unavailable.getClass().getSimpleName() + ").");
            }
            cachedStore = store;
            cachedCurrency = currency;
            expires = now + TimeUnit.SECONDS.toNanos(15);
        }
        if (!cached.isEmpty()) catalog.add("stockForListings", cached);
    }

    static JsonObject read(Connection c, int store, String currency) throws SQLException {
        var result = new JsonObject();
        // Receiving the product catalogue does not create a branch inventory
        // balance. Like View Inventory, show zero available to sell only AFTER
        // matching an active product. Missing/ambiguous products stay unknown.
        // Older snapshots have no key and must match all the physical fields.
        for (var value : rows(c, """
                WITH peers AS (SELECT s.location_id,s.payload->'products' AS listings __PEERS__),
                matches AS (
                  SELECT s.location_id,l.id,p.product_id,
                         count(*) OVER (PARTITION BY s.location_id,l.id) AS candidates,
                         count(*) OVER (PARTITION BY s.location_id,p.product_id) AS listings
                  FROM peers s
                  CROSS JOIN LATERAL jsonb_to_recordset(s.listings)
                      l(id integer,sku text,name text,size text,color text,"_productKey" text)
                  JOIN products p ON lower(btrim(p.sku))=lower(btrim(l.sku))
                    AND lower(btrim(p.name))=lower(btrim(l.name))
                    AND lower(btrim(coalesce(p.color,'')))=lower(btrim(coalesce(l.color,'')))
                    AND (l."_productKey" IS NULL OR l."_productKey"=__PRODUCT_KEY__ OR EXISTS (
                      SELECT 1 FROM catalog_source_ids a
                      WHERE a.entity_table='products' AND a.source_location_id=s.location_id
                        AND a.source_id=l.id AND a.local_uid=p.catalog_uid AND l."_productKey"=__SOURCE_KEY__
                    ))
                    AND (lower(btrim(coalesce(p.size,'')))=lower(btrim(coalesce(l.size,'')))
                      OR (l."_productKey" IS NOT NULL AND
                          (btrim(coalesce(p.size,''))='' OR btrim(coalesce(l.size,''))='')))
                  WHERE l.id>0 AND btrim(l.sku)<>'' AND btrim(l.name)<>''
                    AND p.is_active AND p.product_type='INVENTORY'
                ), held AS (
                  SELECT product_id,sum(quantity) AS quantity FROM storefront.reservations
                  WHERE location_id=? GROUP BY product_id
                )
                SELECT m.location_id,m.id,coalesce(i.quantity_on_hand,0)-coalesce(h.quantity,0) AS available
                FROM matches m LEFT JOIN inventory i ON i.location_id=? AND i.product_id=m.product_id
                LEFT JOIN held h ON h.product_id=m.product_id
                WHERE m.candidates=1 AND m.listings=1
                """.replace("__PEERS__", PEERS).replace("__PRODUCT_KEY__", PRODUCT_KEY_SQL)
                   .replace("__SOURCE_KEY__", SOURCE_KEY_SQL),
                store, currency, store, store)) {
            var row = value.getAsJsonObject();
            long available = row.get("available").getAsLong();
            section(result, text(row, "location_id"), "products")
                    .addProperty(text(row, "id"), available <= 0 ? OUT : available <= 3 ? "Low Stock" : IN);
        }

        // The projected fields deliberately exclude accounts, projects and
        // order history, even when the internal snapshots support checkout.
        JsonArray peers = rows(c, """
                SELECT s.location_id,jsonb_build_object(
                    'customItemCategories',s.payload->'customItemCategories',
                    'shirts',s.payload->'shirts',
                    'sublimationProducts',s.payload->'sublimationProducts',
                    'businessCardsProducts',s.payload->'businessCardsProducts',
                    'largeFormatPrintingProducts',s.payload->'largeFormatPrintingProducts',
                    'laserProducts',s.payload->'laserProducts') AS catalog
                """ + PEERS, store, currency);
        if (peers.isEmpty()) return result;
        Map<String, String> balances = customBalances(c, store);
        for (var value : peers) {
            var row = value.getAsJsonObject();
            var catalog = row.getAsJsonObject("catalog");
            var items = ServiceProductPhotos.items(catalog);
            if (catalog.get("shirts").isJsonArray()) {
                for (var shirt : catalog.getAsJsonArray("shirts")) items.add(shirt.getAsJsonObject());
            }
            for (var item : items) {
                var statuses = statuses(item, balances);
                if (!statuses.isEmpty()) section(result, text(row, "location_id"), "custom")
                        .add(text(item, "id"), statuses);
            }
        }
        return result;
    }

    private static Map<String, String> customBalances(Connection c, int store) throws SQLException {
        Map<String, String> balances = new HashMap<>();
        for (var value : rows(c, """
                SELECT __IDENTITY__,i.has_variants,
                       custom_stock_value(i.custom_item_id,v.custom_variant_id,?,'quantity_on_hand')>0 AS stocked
                FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v
                    ON i.has_variants AND v.custom_item_id=i.custom_item_id AND v.is_active
                WHERE i.is_active AND NOT i.is_archived AND i.product_type='INVENTORY'
                    AND (NOT i.has_variants OR v.custom_variant_id IS NOT NULL)
                """.replace("__IDENTITY__", StorefrontCustomStock.IDENTITY_COLUMNS), store)) {
            var row = value.getAsJsonObject();
            String key = StorefrontCustomStock.itemKey(row);
            if (row.get("has_variants").getAsBoolean()) key = StorefrontCustomStock.variantKey(key, row);
            if (key != null) balances.merge(key, row.get("stocked").getAsBoolean() ? IN : OUT, (a,b) -> "");
        }
        return balances;
    }

    static JsonObject statuses(JsonObject item, Map<String, String> balances) {
        var result = new JsonObject();
        if (!item.has("outOfStock") || text(item, "stockKey").isBlank()) return result;
        var variants = item.getAsJsonArray("variants");
        if (variants == null || variants.isEmpty()) {
            String status = balances.getOrDefault(text(item, "stockKey"), "");
            if (!status.isBlank()) result.addProperty("0", status);
            return result;
        }
        boolean any = false;
        for (var value : variants) {
            var variant = value.getAsJsonObject();
            String status = balances.getOrDefault(text(variant, "stockKey"), "");
            if (status.isBlank()) continue;
            any |= IN.equals(status);
            result.addProperty(text(variant, "id"), status);
        }
        // A known available option is sufficient. All published options must
        // be confirmed empty before the whole design can be called sold out.
        if (any || result.size() == variants.size()) result.addProperty("0", any ? IN : OUT);
        return result;
    }

    private static JsonObject section(JsonObject result, String location, String field) {
        if (!result.has(location)) result.add(location, new JsonObject());
        var store = result.getAsJsonObject(location);
        if (!store.has(field)) store.add(field, new JsonObject());
        return store.getAsJsonObject(field);
    }
}
