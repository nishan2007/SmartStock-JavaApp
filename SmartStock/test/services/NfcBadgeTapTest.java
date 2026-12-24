package services;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class NfcBadgeTapTest {
    private final LanApiClient.LoginResult session = new LanApiClient.LoginResult(
            "test", null, null, null, null, null, null, false, false, 0);

    @Test
    void issuedSessionNeedsNoSecondLogin() throws Exception {
        JsonObject response = new JsonObject();
        response.addProperty("sessionToken", "test");
        var result = LanApiClient.finishBadgeTap(response, () -> session, () -> fail("Duplicate login"));
        assertSame(session, result.session());
        assertFalse(result.pinRequired());
    }

    @Test
    void pinEntryAndFirstTimeSetupDoNotCreateSessions() throws Exception {
        for (boolean configured : new boolean[]{true, false}) {
            JsonObject response = new JsonObject();
            response.addProperty("pinRequired", true);
            response.addProperty("pinConfigured", configured);
            var result = LanApiClient.finishBadgeTap(response, () -> fail(), () -> fail());
            assertTrue(result.pinRequired());
            assertEquals(configured, result.pinConfigured());
            assertNull(result.session());
        }
    }

    @Test
    void onlyExplicitBadgeOnlyStatusUsesLegacyLogin() throws Exception {
        JsonObject response = new JsonObject();
        response.addProperty("pinConfigured", false);
        assertThrows(IOException.class, () -> LanApiClient.finishBadgeTap(response, () -> fail(), () -> fail()));
        response.addProperty("pinRequired", false);
        assertSame(session, LanApiClient.finishBadgeTap(response, () -> fail(), () -> session).session());
    }
}
