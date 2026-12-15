package ui.screens;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EnterInventoryCaseQuantityTest {
    @Test
    void receivingLabelCountAcceptsZeroAndEditedWholeNumbers() {
        assertEquals(24, ReceivingLabelsDialog.labelQuantity(24, "Shirt"));
        assertEquals(5, ReceivingLabelsDialog.labelQuantity(" 5 ", "Shirt"));
        assertEquals(0, ReceivingLabelsDialog.labelQuantity("0", "Shirt"));
        for (String invalid : new String[]{"", "-1", "2.5", "text", "2147483648"}) {
            assertThrows(IllegalArgumentException.class, () -> ReceivingLabelsDialog.labelQuantity(invalid, "Shirt"));
        }
    }
    @Test
    void quantityPerCaseIsMultipliedByNumberOfCases() {
        assertEquals(24L, EnterInventory.calculateTotalToAdd(2, 12));
    }

    @Test
    void oneCaseLeavesQuantityUnchanged() {
        assertEquals(7L, EnterInventory.calculateTotalToAdd(7, 1));
    }

    @Test
    void availableAttributesShareOneDisplayColumn() {
        assertEquals("315 ml / Red / Cherry",
                EnterInventory.availableAttributes("315 ml", "Red", "Cherry"));
        assertEquals("Cherry", EnterInventory.availableAttributes("", null, "Cherry"));
    }
}
