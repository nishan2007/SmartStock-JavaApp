package services;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Reads public retailer metadata for a quote without executing page scripts. */
final class OverseasProductPreview {
    private static final Map<String, String> RETAILERS = Map.ofEntries(
            Map.entry("amazon.com", "Amazon"), Map.entry("www.amazon.com", "Amazon"), Map.entry("a.co", "Amazon"),
            Map.entry("ebay.com", "eBay"), Map.entry("www.ebay.com", "eBay"), Map.entry("ebay.us", "eBay"),
            Map.entry("walmart.com", "Walmart"), Map.entry("www.walmart.com", "Walmart"),
            Map.entry("temu.com", "Temu"), Map.entry("www.temu.com", "Temu"), Map.entry("share.temu.com", "Temu"),
            Map.entry("shein.com", "SHEIN"), Map.entry("www.shein.com", "SHEIN"), Map.entry("us.shein.com", "SHEIN"),
            Map.entry("m.shein.com", "SHEIN"), Map.entry("onelink.shein.com", "SHEIN"));
    private static final Set<String> IMAGE_HOSTS = Set.of("m.media-amazon.com", "images-na.ssl-images-amazon.com",
            "i.ebayimg.com", "i5.walmartimages.com", "img.kwcdn.com", "img.temu.com", "img.ltwebstatic.com");
    private static final int MAX_PAGE = 3_000_000;
    private static final int MAX_PHOTO = 2_000_000;
    private static final Semaphore REQUESTS = new Semaphore(4);

    private OverseasProductPreview() {}

    static JsonObject lookup(String link) {
        URI uri = URI.create(link);
        if (!allowed(uri, false)) {
            throw new IllegalArgumentException("Use an HTTPS product link from Amazon, eBay, Walmart, Temu or SHEIN. You can enter other items manually.");
        }
        if (!REQUESTS.tryAcquire()) throw new IllegalArgumentException("Product import is busy. Try again shortly.");
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            Connection.Response page = fetch(uri, false, deadline);
            URI pageUrl = URI.create(page.url().toExternalForm());
            if (isShein(pageUrl) && !productPath(pageUrl)) {
                throw new IllegalArgumentException("SHEIN did not open a product page. Open the share link and paste the product page URL, or enter the item manually.");
            }
            Product product = parse(page.parse(), pageUrl);
            if (product.description().isBlank()) {
                throw new IllegalArgumentException("This page did not share product details. Enter the item manually.");
            }
            JsonObject result = new JsonObject();
            result.addProperty("description", product.description());
            result.addProperty("seller", RETAILERS.get(host(pageUrl)));
            result.addProperty("options", product.options());
            result.addProperty("availableOptions", product.availableOptions());
            attachPhoto(result, pageUrl, product.image(), deadline);
            return result;
        } catch (IOException error) {
            throw new IllegalArgumentException("Could not read this product page. Check the link or enter the item manually.");
        } finally {
            REQUESTS.release();
        }
    }

    static boolean allowed(URI uri, boolean image) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && (RETAILERS.containsKey(host(uri)) || (image && IMAGE_HOSTS.contains(host(uri))));
    }

    private static String host(URI uri) {
        return uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    private static boolean isShein(URI uri) {
        return "SHEIN".equals(RETAILERS.get(host(uri)));
    }

    static boolean isSheinVerification(URI uri) {
        return isShein(uri) && uri.getPath().matches("(?:/[a-zA-Z-]+)?/risk(?:/.*)?");
    }

    private static Connection.Response fetch(URI uri, boolean image, long deadline) throws IOException {
        int limit = image ? MAX_PHOTO : MAX_PAGE;
        for (int hop = 0; hop <= 3; hop++) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0 || !allowed(uri, image)) throw new IOException("Product request unavailable");
            if (!image && isSheinVerification(uri)) {
                throw new IllegalArgumentException("SHEIN requires browser verification for this link. Open the listing in your browser and enter the item details manually.");
            }
            Connection.Response response = Jsoup.connect(uri.toASCIIString()).proxy(Proxy.NO_PROXY)
                    .followRedirects(false).ignoreHttpErrors(true).ignoreContentType(true)
                    .timeout((int) remaining).maxBodySize(limit + 1)
                    .header("Accept", image ? "image/jpeg,image/png" : "text/html,application/xhtml+xml")
                    .execute();
            int status = response.statusCode();
            if (Set.of(301, 302, 303, 307, 308).contains(status)) {
                String redirect = response.header("Location");
                response.bodyStream().close();
                if (redirect == null) break;
                try { uri = uri.resolve(redirect); }
                catch (IllegalArgumentException error) { throw new IOException("Invalid retailer redirect", error); }
                continue;
            }
            String type = response.contentType();
            if (status != 200 || type == null) { response.bodyStream().close(); break; }
            String mime = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
            Set<String> accepted = image ? Set.of("image/jpeg", "image/png") : Set.of("text/html", "application/xhtml+xml");
            if (!accepted.contains(mime)) { response.bodyStream().close(); break; }
            if (response.bodyAsBytes().length > limit) break;
            return response;
        }
        throw new IOException("Unsupported retailer response");
    }

    private static void attachPhoto(JsonObject output, URI page, String image, long deadline) {
        if (image.isBlank()) return;
        try {
            byte[] bytes = fetch(page.resolve(image), true, deadline).bodyAsBytes();
            output.addProperty("imageType", OverseasOrderService.photoType(bytes));
            output.addProperty("imageBase64", Base64.getEncoder().encodeToString(bytes));
        } catch (IOException | IllegalArgumentException ignored) {
            // Text can still be imported when the retailer photo is unavailable.
        }
    }

    record Product(String description, String options, String availableOptions, String image) {}

    static Product parse(Document page, URI pageUrl) {
        List<JsonObject> products = new ArrayList<>();
        for (Element script : page.select("script[type=application/ld+json]")) {
            try { collectProducts(JsonParser.parseString(script.data()), products, 0); }
            catch (JsonParseException ignored) { /* Try the remaining metadata. */ }
        }
        JsonObject group = products.stream().filter(p -> type(p, "ProductGroup")).findFirst().orElse(null);
        List<JsonObject> variants = new ArrayList<>();
        if (group != null) collectProducts(group.get("hasVariant"), variants, 0);
        JsonObject selected = variants.stream().filter(p -> matchesPage(p, pageUrl)).findFirst().orElse(null);
        JsonObject product = selected != null ? selected : group != null ? group : products.stream().findFirst().orElse(null);
        if (product == null && !meta(page, "og:type").equalsIgnoreCase("product") && !productPath(pageUrl)) {
            return new Product("", "", "", "");
        }

        String name = first(value(product, "name"), value(group, "name"), meta(page, "og:title"));
        String detail = first(value(product, "description"), value(group, "description"), meta(page, "og:description"));
        String description = name.isBlank() || detail.isBlank() || name.equalsIgnoreCase(detail)
                ? first(name, detail) : name + " — " + detail;
        String size = variantValue(product, "size"), color = variantValue(product, "color");
        String options = join(size.isBlank() ? "" : "Size " + size, color.isBlank() ? "" : "Colour " + color);
        String available = join(choices(variants, "size", "Sizes"), choices(variants, "color", "Colours"));
        String image = first(property(product, "image"), property(group, "image"),
                meta(page, "og:image:secure_url"), meta(page, "og:image"), meta(page, "twitter:image"));
        return new Product(limit(description, 1000), limit(options, 1000), limit(available, 500), image);
    }

    private static boolean productPath(URI page) {
        String path = page.getPath();
        return switch (RETAILERS.getOrDefault(host(page), "")) {
            case "Amazon" -> path.matches(".*/(?:dp|gp/product)/[A-Za-z0-9]{10}(?:/.*)?");
            case "eBay" -> path.startsWith("/itm/");
            case "Walmart" -> path.startsWith("/ip/");
            case "Temu" -> path.matches(".*-g-[0-9]+\\.html");
            case "SHEIN" -> path.matches(".*-p-[0-9]+(?:-cat-[0-9]+)?\\.html");
            default -> false;
        };
    }

    private static void collectProducts(JsonElement node, List<JsonObject> products, int depth) {
        if (node == null || depth > 12 || products.size() >= 100) return;
        if (node instanceof JsonArray array) {
            for (JsonElement item : array) collectProducts(item, products, depth + 1);
        } else if (node instanceof JsonObject object) {
            if (type(object, "Product") || type(object, "ProductGroup")) products.add(object);
            collectProducts(object.get("@graph"), products, depth + 1);
            collectProducts(object.get("mainEntity"), products, depth + 1);
        }
    }

    private static boolean type(JsonObject object, String expected) {
        JsonElement types = object.get("@type");
        if (types instanceof JsonArray array) return array.asList().stream().anyMatch(t -> typeName(t, expected));
        return typeName(types, expected);
    }

    private static boolean typeName(JsonElement type, String expected) {
        String name = string(type);
        return name.equals(expected) || name.equals("https://schema.org/" + expected) || name.equals("http://schema.org/" + expected);
    }

    private static boolean matchesPage(JsonObject variant, URI page) {
        String url = property(variant, "url");
        if (url.isBlank()) return false;
        try { return page.equals(page.resolve(url)); }
        catch (IllegalArgumentException error) { return false; }
    }

    private static String choices(List<JsonObject> variants, String field, String label) {
        Set<String> values = new LinkedHashSet<>();
        for (JsonObject variant : variants) {
            String value = limit(variantValue(variant, field), 50);
            if (!value.isBlank()) values.add(value);
            if (values.size() == 12) break;
        }
        return values.isEmpty() ? "" : label + " " + String.join(", ", values);
    }

    private static String property(JsonObject object, String key) {
        return object == null ? "" : property(object.get(key), 0);
    }

    private static String property(JsonElement element, int depth) {
        if (depth > 8) return "";
        if (element instanceof JsonArray array) {
            for (JsonElement value : array) {
                String text = property(value, depth + 1);
                if (!text.isBlank()) return text;
            }
        } else if (element instanceof JsonObject object) {
            return first(string(object.get("contentUrl")), string(object.get("url")), string(object.get("name")), string(object.get("value")));
        }
        return string(element);
    }

    private static String string(JsonElement element) {
        return element != null && element.isJsonPrimitive() ? element.getAsString().strip() : "";
    }

    private static String value(JsonObject object, String key) {
        return Jsoup.parseBodyFragment(property(object, key)).text();
    }

    private static String variantValue(JsonObject product, String key) {
        String direct = value(product, key);
        if (!direct.isBlank() || product == null) return direct;
        JsonElement additional = product.get("additionalProperty");
        Iterable<JsonElement> properties = additional instanceof JsonArray array ? array
                : additional instanceof JsonObject object ? List.of(object) : List.of();
        for (JsonElement entry : properties) {
            if (!(entry instanceof JsonObject property)) continue;
            String label = value(property, "name").toLowerCase(Locale.ROOT);
            boolean match = key.equals("size") ? Set.of("size", "shoe size", "clothing size").contains(label)
                    : Set.of("color", "colour", "actual color", "actual colour").contains(label);
            if (match) return value(property, "value");
        }
        return "";
    }

    private static String meta(Document page, String key) {
        Element element = page.selectFirst("meta[property='" + key + "'], meta[name='" + key + "']");
        return element == null ? "" : element.attr("content").strip().replaceAll("\\s+", " ");
    }

    private static String first(String... values) {
        for (String value : values) if (!value.isBlank()) return value;
        return "";
    }

    private static String join(String left, String right) {
        return left.isBlank() || right.isBlank() ? first(left, right) : left + " · " + right;
    }

    private static String limit(String value, int length) {
        if (value.length() <= length) return value;
        int end = Character.isHighSurrogate(value.charAt(length - 1)) ? length - 1 : length;
        return value.substring(0, end).stripTrailing();
    }
}
