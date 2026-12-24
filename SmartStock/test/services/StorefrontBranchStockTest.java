package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StorefrontBranchStockTest {
    private static JsonObject item() {
        return JsonParser.parseString("""
                {"id":103,"outOfStock":false,"stockKey":"parent","variants":[
                  {"id":301,"stockKey":"blue"},{"id":302,"stockKey":"red"}]}
                """).getAsJsonObject();
    }

    @Test void requiresUnambiguousPermanentIdentityAndPhysicalOptions() {
        String mug = StorefrontCustomStock.key("", "M-1", "Mug", "20oz", "");
        assertNotNull(mug);
        assertEquals(mug, StorefrontCustomStock.key("", "M-1", "Mug", "20 oz", ""));
        assertEquals(mug, StorefrontCustomStock.key("", " m-1 ", "MUG", "20oz ", null));
        assertNotEquals(mug, StorefrontCustomStock.key("", "M-1", "Mug", "30oz", ""));
        assertNotEquals(mug, StorefrontCustomStock.key("", "M-2", "Mug", "20oz", ""));
        assertNull(StorefrontCustomStock.key("", " ", "Mug", "20oz", ""));
        assertNull(StorefrontCustomStock.key(null, "B-1", "Blue", "M", "Blue"));
        assertNotEquals(StorefrontCustomStock.key(mug, "B-1", "Blue", "M", "Blue"),
                StorefrontCustomStock.key(mug, "B-1", "Blue", "L", "Blue"));
    }

    @Test void neverExtrapolatesMissingOptionsOrUsesTheOtherStoresBalance() {
        var item = item();
        var unknown = StorefrontBranchStock.statuses(item, Map.of("blue","Out of Stock","red",""));
        assertEquals(1, unknown.size());
        assertEquals("Out of Stock", unknown.get("301").getAsString());
        var available = StorefrontBranchStock.statuses(item, Map.of("red","In Stock"));
        assertEquals("In Stock", available.get("0").getAsString());
        assertFalse(available.has("301"));
        var gone = StorefrontBranchStock.statuses(item, Map.of("red","Out of Stock","blue","Out of Stock"));
        assertEquals("Out of Stock", gone.get("0").getAsString());
        assertEquals(item(), item);
        item.remove("outOfStock");
        assertTrue(StorefrontBranchStock.statuses(item, Map.of("red","In Stock")).isEmpty());
    }

    @Test void supportsItemsWithoutVariantsAndTheSingleShirtOption() {
        var item = item();
        item.remove("variants");
        assertEquals("Out of Stock", StorefrontBranchStock.statuses(item, Map.of("parent","Out of Stock"))
                .get("0").getAsString());
        item.add("variants", JsonParser.parseString("[{\"id\":0,\"stockKey\":\"parent\"}]"));
        assertEquals("In Stock", StorefrontBranchStock.statuses(item, Map.of("parent","In Stock")).get("0").getAsString());
        item.remove("stockKey");
        assertTrue(StorefrontBranchStock.statuses(item, Map.of("parent","In Stock")).isEmpty());
    }
}
