package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.OrderLineRequest;
import services.CustomOrderDataService.PrintAddonRequest;
import services.LanJson;

import javax.swing.*;
import java.awt.Container;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CustomOrderPrintLinesTest {
    @Test void showsAndRestoresOneFieldForEachPrintLine() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var fields = new CustomOrderPrintLines(input -> {});
            fields.showFields(1);
            assertFalse(fields.isVisible());
            fields.showFields(3);
            assertTrue(fields.isVisible());
            assertEquals(3, inputs(fields).size());
            inputs(fields).get(0).setText("Happy birthday");
            inputs(fields).get(2).setText("Deckers");
            fields.showFields(CustomOrderPrintLines.count(""));
            fields.showFields(3);
            String text = fields.describe("Front | Colour: White");
            assertEquals("Front | Colour: White\nPrint line 1: Happy birthday\nPrint line 2:\nPrint line 3: Deckers", text);

            var saved = CustomOrderPrintLines.read(text);
            var reopened = new CustomOrderPrintLines(input -> {});
            reopened.restore(3, saved.lines());
            assertEquals(List.of("Happy birthday", "", "Deckers"),
                    inputs(reopened).stream().map(JTextField::getText).toList());
            reopened.showFields(2);
            assertEquals("Front | Colour: White\nPrint line 1: Happy birthday\nPrint line 2:",
                    reopened.describe(saved.description()));
            reopened.clear();
            assertEquals("Front | Colour: White", reopened.describe(saved.description()));
        });
    }

    @Test void savesPrintTextInTheExistingRequestAlongsideOptionalPerShirtText() {
        var gson = LanJson.create();
        var printText = new CustomOrderPrintLines.Content("Front", List.of("Happy birthday", "Deckers"));
        var addon = new PrintAddonRequest(1L, "Vinyl", 2L, "Text", "PER_LINE", printText.format(), 2, BigDecimal.TEN);
        var requestJson = new com.google.gson.JsonObject();
        requestJson.add("printAddons", gson.toJsonTree(List.of(addon)));
        var request = gson.fromJson(requestJson, OrderLineRequest.class);
        var personalized = CustomOrderShirtText.apply(request, new CustomOrderShirtText.Slot("item:1", "M", 1),
                List.of(Map.of("item:1", "Taylor")));

        var reopenedAddon = gson.fromJson(gson.toJson(personalized.request()), OrderLineRequest.class).printAddons().get(0);
        var restored = CustomOrderPrintLines.read(reopenedAddon.printDescription());
        assertEquals("Front | Text: Taylor", restored.description());
        assertEquals(printText.lines(), restored.lines());
        assertEquals(2, reopenedAddon.printLineCount());
        assertEquals(BigDecimal.TEN, reopenedAddon.printCharge());
        assertEquals("Legacy description", CustomOrderPrintLines.read("Legacy description").description());
    }

    private static List<JTextField> inputs(CustomOrderPrintLines fields) {
        Container rows = (Container) fields.getViewport().getView();
        return Arrays.stream(rows.getComponents()).filter(JTextField.class::isInstance).map(JTextField.class::cast).toList();
    }
}
