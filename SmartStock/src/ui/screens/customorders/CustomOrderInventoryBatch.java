package ui.screens.customorders;

import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.OrderLineRequest;
import services.CustomOrderDataService.PrintAddonRequest;
import services.LanApiClient.CatalogProduct;
import utils.CurrencyFormatter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class CustomOrderInventoryBatch {
    private CustomOrderInventoryBatch() {}

    record Selection(CatalogProduct product, int quantity) {}
    record Unit(CustomItemOption item, CustomOrderShirtText.Applied applied) {}

    static String typeLabel(String type) {
        return switch (type) {
            case "SERVICE" -> "Service";
            case "NON_INVENTORY" -> "Non-inventory item";
            case "INVENTORY" -> "Inventory item";
            default -> throw new IllegalArgumentException("Unsupported product type.");
        };
    }

    static boolean supported(CatalogProduct product) {
        return product.productId() > 0 && product.productType() != null
                && Set.of("INVENTORY", "SERVICE", "NON_INVENTORY").contains(product.productType());
    }

    static boolean tracksStock(CatalogProduct product) {
        return "INVENTORY".equals(product.productType());
    }

    static String displayName(CatalogProduct product) {
        return product.brandName()==null || product.brandName().isBlank()
                ? product.name() : product.name()+" · "+product.brandName();
    }

    static String label(CatalogProduct product) {
        return Stream.of(product.name(), product.size(), product.color(), product.sku())
                .filter(value -> value != null && !value.isBlank())
                .collect(Collectors.joining(" / "));
    }

    static List<CustomOrderShirtText.Slot> slots(List<Selection> selection) {
        var slots = new ArrayList<CustomOrderShirtText.Slot>();
        for (var row : selection) {
            for (int index = 0; index < row.quantity(); index++) {
                int piece = index + 1;
                slots.add(new CustomOrderShirtText.Slot("inventory:" + row.product().productId() + ":" + piece,
                        label(row.product()), piece));
            }
        }
        return List.copyOf(slots);
    }

    static Set<String> removedText(List<Selection> selection, List<Map<String, String>> entries) {
        Set<String> remaining = slots(selection).stream().map(CustomOrderShirtText.Slot::key)
                .collect(Collectors.toSet());
        return entries.stream().flatMap(entry -> entry.entrySet().stream())
                .filter(entry -> !entry.getValue().isBlank() && !remaining.contains(entry.getKey()))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    static void validate(List<Selection> selection, IntUnaryOperator alreadyInCart) {
        if (selection.isEmpty()) throw new IllegalArgumentException("Select at least one inventory item.");
        Set<Integer> products = new HashSet<>();
        for (var row : selection) {
            var product = row.product();
            if (!supported(product) || !products.add(product.productId()))
                throw new IllegalArgumentException("Select each inventory item once.");
            if (product.price() == null || product.price().signum() < 0)
                throw new IllegalArgumentException(label(product) + " needs a selling price.");
            if (row.quantity() < 1 || row.quantity() > 10_000)
                throw new IllegalArgumentException("Enter a quantity between 1 and 10,000.");
            if (!tracksStock(product)) continue;
            long available = (long) product.quantityOnHand() - alreadyInCart.applyAsInt(product.productId());
            if (row.quantity() > available)
                throw new IllegalArgumentException(label(product) + " has " + Math.max(0, available)
                        + " available after items already in this order.");
        }
    }

    static BigDecimal addOnCharge(List<PrintAddonRequest> addOns) {
        return addOns.stream().map(PrintAddonRequest::printCharge).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal discount(BigDecimal original, BigDecimal percent) {
        return original.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal unitPrice(BigDecimal original, BigDecimal discount) {
        return CurrencyFormatter.normalize(original.subtract(discount).max(BigDecimal.ZERO));
    }

    static BigDecimal subtotal(List<Selection> selection, List<PrintAddonRequest> addOns, BigDecimal percent) {
        BigDecimal charge = addOnCharge(addOns);
        BigDecimal subtotal = BigDecimal.ZERO;
        for (var row : selection) {
            BigDecimal original = row.product().price().add(charge);
            subtotal = subtotal.add(unitPrice(original, discount(original, percent))
                    .multiply(BigDecimal.valueOf(row.quantity())));
        }
        return subtotal;
    }

    static List<Unit> expand(List<Selection> selection, List<PrintAddonRequest> addOns,
                             List<Map<String, String>> entries, String notes, BigDecimal percent,
                             String discountReason, String approvalToken) {
        var slots = slots(selection);
        CustomOrderShirtText.validate(slots, entries);
        if (addOns.stream().anyMatch(addOn -> addOn.printCharge().signum() < 0))
            throw new IllegalArgumentException("Enter a non-negative add-on charge.");
        BigDecimal charge = addOnCharge(addOns);
        int lineCount = addOns.stream().mapToInt(PrintAddonRequest::printLineCount).sum();
        var units = new ArrayList<Unit>();
        int slotIndex = 0;
        for (var row : selection) {
            var product = row.product();
            var price = product.price();
            var item = new CustomItemOption(null, product.name(), product.size(), product.color(), product.sku(),
                    product.productType(), "FIXED", price, false, null, null, null, null, null,product.imageUrl());
            BigDecimal original = price.add(charge);
            BigDecimal reduction = discount(original, percent);
            var request = new OrderLineRequest(null, null, product.name(), null, "FIXED",
                    unitPrice(original, reduction), typeLabel(product.productType()) + " | SKU: " + Objects.toString(product.sku(), ""),
                    notes, null, null, null, null, null, price, price, null, null, null, null,
                    charge, lineCount, original, percent, reduction, null, null, discountReason, BigDecimal.ZERO,
                    price, null, null, null, null, addOns, approvalToken, null, product.size(), product.color(),
                    null, product.productId());
            for (int index = 0; index < row.quantity(); index++) {
                units.add(new Unit(item, CustomOrderShirtText.apply(request, slots.get(slotIndex++), entries)));
            }
        }
        return List.copyOf(units);
    }
}
