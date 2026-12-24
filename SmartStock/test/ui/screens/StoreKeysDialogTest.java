package ui.screens;

import org.junit.jupiter.api.Test;
import services.StoreKeys;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StoreKeysDialogTest {
    @Test void statusIncludesVisibleHolderAndHandlesRedactedNames() {
        var key = checkedOut("Alice");
        assertEquals("Checked out · Alice", StoreKeysDialog.statusText(key, false));
        assertEquals("With you · Alice", StoreKeysDialog.statusText(key, true));
        assertEquals("Checked out", StoreKeysDialog.statusText(checkedOut(null), false));
        assertEquals("Checked out", StoreKeysDialog.statusText(checkedOut(" "), false));
    }

    private static StoreKeys.Key checkedOut(String name) {
        return new StoreKeys.Key(UUID.randomUUID(), 1, "Door", false, true, 1,
                UUID.randomUUID(), name == null ? null : 2, name, null);
    }
}
