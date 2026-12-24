package services;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CustomItemWebValidationTest {
    // Deckers returns IllegalArgumentException as a field error and hides SQL failures.
    private static void rejected(JsonObject item, String message) {
        JsonObject request = new JsonObject();
        request.add("item", item);
        var error = assertThrows(IllegalArgumentException.class, () ->
                LanCustomOrderCatalogAdminService.mutate(null, "SAVE_ITEM", request, 2));
        assertTrue(error.getMessage().contains(message), error::getMessage);
    }

    @Test void checksPriceAndAreaBeforeWriting() {
        JsonObject item = new JsonObject();
        rejected(item, "Item name");
        item.addProperty("name", "Banner");
        item.addProperty("categoryId", 0);
        rejected(item, "department");
        item.addProperty("categoryId", 1);
        item.addProperty("pricingType", "FIXED");
        rejected(item, "price is required");
        item.addProperty("pricingType", "AREA");
        item.addProperty("fixedPrice", 100);
        item.addProperty("maxWidth", 12);
        rejected(item, "maximum width and length");
    }

    @Test void checksTemplateAndOrderMeasurements() {
        JsonObject item = new JsonObject();
        item.addProperty("name", "Mug");
        item.addProperty("templateWidth", 5);
        rejected(item, "template dimensions");
        item.addProperty("templateHeight", 4);
        rejected(item, "valid unit");
        item.addProperty("templateUnit", "IN");
        item.addProperty("templateUsesOrderArea", true);
        rejected(item, "only for area-priced items");
    }
}
