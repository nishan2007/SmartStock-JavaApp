package services;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Shared catalog matching for item details, inventory rows, and scanner identifiers. */
public final class CustomCatalogSearch {
    private CustomCatalogSearch() { }

    public static boolean matches(String text, List<String> identifiers, String query) {
        if (query == null || query.isBlank()) return true;
        List<String> candidates = BarcodeNormalizer.lookupCandidates(query);
        if (identifiers != null && identifiers.stream().anyMatch(id -> {
            String normalized = BarcodeNormalizer.normalize(id);
            return !normalized.isEmpty() && candidates.contains(normalized);
        })) return true;
        StringBuilder searchable = new StringBuilder(text == null ? "" : text);
        if (identifiers != null) identifiers.forEach(id -> searchable.append(' ').append(id == null ? "" : id));
        return wordsMatch(searchable.toString(), query);
    }

    // Match the start of a word, so "red" cannot match the end of "collared".
    public static boolean wordsMatch(String text, String query) {
        String upper = text.toUpperCase(java.util.Locale.ROOT);
        for (String token : terms(query)) {
            int at = upper.indexOf(token);
            while (at > 0 && Character.isLetterOrDigit(upper.charAt(at - 1)))
                at = upper.indexOf(token, at + 1);
            if (at < 0) return false;
        }
        return true;
    }

    public static String inventoryQuery(String query) {
        return String.join(" ",terms(query));
    }

    private static List<String> terms(String query) {
        return ProductSearchHelper.tokens(query).stream()
                .map(token -> token.equals("SHIRTS") ? "SHIRT" : token).toList();
    }

    static String predicate(String expression, String query) {
        return String.join(" AND ", java.util.Collections.nCopies(
                ProductSearchHelper.tokens(query).size(), expression + " ~* ?"));
    }

    static int bind(java.sql.PreparedStatement statement, int index, String query) throws java.sql.SQLException {
        for (String token : terms(query)) {
            StringBuilder pattern = new StringBuilder("(^|[^[:alnum:]])");
            for (char c : token.toCharArray()) {
                if ("\\.^$|?*+()[]{}".indexOf(c) >= 0) pattern.append('\\');
                pattern.append(c);
            }
            statement.setString(index++, pattern.toString());
        }
        return index;
    }

    public static boolean matchesItem(LanCustomOrderCatalogAdminService.Item item, String query) {
        if ((item.variants()==null || item.variants().isEmpty()) && matches(fields(item.name(),item.description(),item.size(),item.color(),item.brand(),item.categoryName(),item.itemType(),item.pricingType(),Long.toString(item.itemId())),
                identifiers(item.sku(),item.barcode(),item.extraBarcodes()),query)) return true;
        return item.variants()!=null && item.variants().stream().anyMatch(variant -> matches(
                fields(item.name(),item.description(),item.categoryName(),item.itemType(),item.pricingType(),Long.toString(item.itemId()),variant.name(),
                        effective(variant.size(),item.size()),effective(variant.color(),item.color()),effective(variant.brand(),item.brand())),
                Stream.concat(identifiers(item.sku(),item.barcode(),item.extraBarcodes()).stream(), identifiers(variant.sku(),variant.barcode(),variant.extraBarcodes()).stream()).toList(),query));
    }

    private static String effective(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static List<String> identifiers(String sku,String barcode,List<String> extras) {
        List<String> values=new ArrayList<>();values.add(sku);values.add(barcode);
        if(extras!=null)values.addAll(extras);
        return values;
    }
    private static String fields(String... values) {
        return Stream.of(values).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.joining(" "));
    }
}
