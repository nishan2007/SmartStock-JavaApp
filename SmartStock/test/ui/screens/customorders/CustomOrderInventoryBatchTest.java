package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.PrintAddonRequest;
import services.LanApiClient.CatalogProduct;
import services.LanJson;
import services.ServerCustomOrderDataService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static ui.screens.customorders.CustomOrderInventoryBatch.Selection;

class CustomOrderInventoryBatchTest {
    private static final CatalogProduct MEDIUM = product(17, "Shirt", "M", "Black", "SHIRT-M", 100, 8);
    private static final CatalogProduct LARGE = product(18, "Shirt", "L", "Black", "SHIRT-L", 120, 3);
    private static final CatalogProduct CAP = product(25, "Cap", null, "White", "CAP-W", 80, 2);
    private static final PrintAddonRequest PRINT = new PrintAddonRequest(1L, "Vinyl", 2L, "Small",
            "FIXED_PRESET", "Front", 1, BigDecimal.valueOf(30));
    private static final PrintAddonRequest BACK = new PrintAddonRequest(1L, "Vinyl", 2L, "Small",
            "FIXED_PRESET", "Back", 1, BigDecimal.valueOf(20));

    @Test
    void expandsMixedProductsWithSharedAddOnsAndTextForEachPiece() {
        var selection = List.of(new Selection(MEDIUM, 2), new Selection(LARGE, 1), new Selection(CAP, 1));
        var addOns = List.of(PRINT, BACK);
        var entries = List.of(Map.of("inventory:17:1", "Ava", "inventory:17:2", "Kai",
                "inventory:25:1", "Noor"), Map.of("inventory:17:2", "10"));
        CustomOrderInventoryBatch.validate(selection, ignored -> 0);
        var units = CustomOrderInventoryBatch.expand(selection, addOns, entries, "Use artwork on file",
                BigDecimal.TEN, "Group discount", null);
        var lines = units.stream().map(unit -> unit.applied().request()).toList();

        assertEquals(List.of(17, 17, 18, 25), lines.stream().map(line -> line.inventoryProductId()).toList());
        assertEquals(List.of("Front | Text: Ava", "Front | Text: Kai", "Front", "Front | Text: Noor"),
                lines.stream().map(line -> line.printAddons().get(0).printDescription()).toList());
        assertEquals("Back | Text: 10", lines.get(1).printAddons().get(1).printDescription());
        assertEquals("Back", lines.get(3).printAddons().get(1).printDescription());
        assertEquals("L", lines.get(2).itemSize());
        assertEquals("White", lines.get(3).itemColor());
        assertEquals(BigDecimal.valueOf(120), lines.get(2).baseItemPrice());
        assertEquals(BigDecimal.valueOf(50), lines.get(2).printCharge());
        assertEquals(BigDecimal.valueOf(153), lines.get(2).unitPrice());
        assertEquals(BigDecimal.valueOf(540), CustomOrderInventoryBatch.subtotal(selection, addOns, BigDecimal.TEN));
        assertEquals("Use artwork on file", lines.get(3).orderInstructions());

        var gson = LanJson.create();
        var heldLines = units.stream().map(unit -> new CustomOrderHeldDraft.Line(unit.applied().request(),
                unit.item(), null, List.of(), null, unit.applied().saved())).toList();
        var draft = new CustomOrderHeldDraft(null, false, false, "", "", null, "", "", "", heldLines, List.of());
        assertEquals(draft, gson.fromJson(gson.toJson(draft), CustomOrderHeldDraft.class));
        assertEquals(List.of("Kai", "10"), heldLines.get(1).personalization().texts());
        assertEquals(addOns, heldLines.get(2).personalization().sharedAddons());
        var serverLine = gson.fromJson(gson.toJson(lines.get(3)), ServerCustomOrderDataService.OrderLineRequest.class);
        assertEquals(25, serverLine.inventoryProductId());
        assertEquals("Front | Text: Noor", serverLine.printAddons().get(0).printDescription());
    }

    @Test
    void quantityChangesPreserveTextForSurvivingPieces() {
        var existing = List.of(Map.of("inventory:17:1", "Ava", "inventory:17:2", "Kai",
                "inventory:18:1", "Noor"));
        var changed = List.of(new Selection(LARGE, 2), new Selection(CAP, 1), new Selection(MEDIUM, 1));
        assertEquals(Set.of("inventory:17:2"), CustomOrderInventoryBatch.removedText(changed, existing));
        var slots = CustomOrderInventoryBatch.slots(changed);
        assertEquals(List.of("inventory:18:1", "inventory:18:2", "inventory:25:1", "inventory:17:1"),
                slots.stream().map(CustomOrderShirtText.Slot::key).toList());
        assertEquals("Shirt / L / Black / SHIRT-L", slots.get(0).size());
        assertThrows(IllegalArgumentException.class, () -> CustomOrderShirtText.validate(slots, existing));
    }

    @Test
    void rejectsInvalidOrUnavailableQuantitiesAcrossTheWholeSelection() {
        assertThrows(IllegalArgumentException.class, () -> CustomOrderInventoryBatch.validate(List.of(), id -> 0));
        assertThrows(IllegalArgumentException.class, () -> CustomOrderInventoryBatch.validate(
                List.of(new Selection(MEDIUM, 1), new Selection(MEDIUM, 1)), id -> 0));
        assertThrows(IllegalArgumentException.class, () -> CustomOrderInventoryBatch.validate(
                List.of(new Selection(MEDIUM, 0)), id -> 0));
        var selection = List.of(new Selection(MEDIUM, 1), new Selection(LARGE, 2));
        assertDoesNotThrow(() -> CustomOrderInventoryBatch.validate(selection, id -> id == 18 ? 1 : 0));
        var failure = assertThrows(IllegalArgumentException.class, () ->
                CustomOrderInventoryBatch.validate(selection, id -> id == 18 ? 2 : 0));
        assertTrue(failure.getMessage().contains("SHIRT-L"));
    }

    private static CatalogProduct product(int id, String name, String size, String colour,
                                          String sku, int price, int quantity) {
        return new CatalogProduct(id, name, size, "", sku, BigDecimal.valueOf(price), "INVENTORY",
                null, quantity, null, null, null, null, colour, null, null, null);
    }
}
