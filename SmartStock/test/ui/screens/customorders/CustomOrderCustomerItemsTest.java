package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomerSuppliedItem;
import services.CustomOrderDataService.PrintAddonRequest;
import services.LanJson;
import services.ServerCustomOrderDataService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CustomOrderCustomerItemsTest {
    private static final CustomOrderCustomerItems.Selection SHIRTS = new CustomOrderCustomerItems.Selection(
            UUID.randomUUID(), new CustomerSuppliedItem("Shirt", "Navy", "L", ""), 3);
    private static final CustomOrderCustomerItems.Selection BAGS = new CustomOrderCustomerItems.Selection(
            UUID.randomUUID(), new CustomerSuppliedItem("Tote bag", "White", "", "Canvas Co"), 2);
    private static final PrintAddonRequest PRINT = new PrintAddonRequest(1L, "Vinyl", 2L, "Small",
            "FIXED_PRESET", "Front logo", 1, BigDecimal.valueOf(500));

    @Test
    void expandsDifferentQuantitiesWithTheSamePrintAndExistingServerPricing() {
        var units = CustomOrderCustomerItems.expand(List.of(SHIRTS, BAGS), List.of(PRINT), List.of(),
                "Use the supplied logo", BigDecimal.TEN, "Repeat customer", "approval", false);
        assertEquals(List.of(SHIRTS.item(), SHIRTS.item(), SHIRTS.item(), BAGS.item(), BAGS.item()),
                units.stream().map(unit -> unit.applied().request().customerItem()).toList());
        var gson = LanJson.create();
        for (var unit : units) {
            var line = unit.applied().request();
            assertEquals(List.of(PRINT), line.printAddons());
            assertEquals(0, line.baseItemPrice().signum());
            assertEquals(0, BigDecimal.valueOf(450).compareTo(line.unitPrice()));
            assertEquals("approval", line.lineDiscountApprovalToken());
            assertEquals("Use the supplied logo", line.orderInstructions());
            assertNull(line.inventoryProductId());
            assertDoesNotThrow(() -> CustomerSuppliedItem.validate(gson.fromJson(gson.toJsonTree(line),
                    ServerCustomOrderDataService.OrderLineRequest.class)));
        }
    }

    @Test
    void optionalPieceTextFollowsTheItemWhenRowsMove() {
        var lastBag = CustomOrderCustomerItems.slots(List.of(SHIRTS, BAGS)).get(4);
        var units = CustomOrderCustomerItems.expand(List.of(BAGS, SHIRTS), List.of(PRINT),
                List.of(Map.of(lastBag.key(), "Leah")), "", BigDecimal.ZERO, "", null, false);
        assertEquals(List.of("Front logo", "Front logo | Text: Leah", "Front logo", "Front logo", "Front logo"),
                units.stream().map(unit -> unit.applied().request().printAddons().get(0).printDescription()).toList());
    }

    @Test
    void requiresPrintForFinalPricingAndAllowsPendingPricing() {
        var items = List.of(SHIRTS, BAGS);
        assertThrows(IllegalArgumentException.class, () -> CustomOrderCustomerItems.expand(items, List.of(),
                List.of(), "", BigDecimal.ZERO, "", null, false));
        var units = CustomOrderCustomerItems.expand(items, List.of(), List.of(), "", BigDecimal.ZERO, "", null, true);
        assertEquals(5, units.size());
        assertTrue(units.stream().allMatch(unit -> unit.applied().request().printAddons().isEmpty()));
    }
}
