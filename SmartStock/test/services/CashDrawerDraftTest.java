package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CashDrawerDraftTest {
    @Test void draftStorageKeepsTheTwoCountersSeparateAndAcceptsOldRows() {
        var body = JsonParser.parseString("""
                {"denominationCounts":{"100":3},"overseasDenominationCounts":{"100":0,"20":1}}
                """).getAsJsonObject();
        String json = CashDrawerCountHistoryService.draftCounts(body).toString();
        assertEquals(Map.of("100", 3), CashDrawerCountHistoryService.registerCounts(json));
        assertEquals(Map.of("100", 0, "20", 1), CashDrawerCountHistoryService.overseasCounts(json));
        assertTrue(CashDrawerCountHistoryService.overseasCounts("{\"100\":3}").isEmpty());
        for (String bad : new String[]{"{\"10\":1}", "{\"20\":-1}", "{\"20\":1.5}", "{\"20\":2147483648}"}) {
            body.add("overseasDenominationCounts", JsonParser.parseString(bad));
            assertThrows(IllegalArgumentException.class, () -> CashDrawerCountHistoryService.draftCounts(body));
        }
    }

    @Test void reloadFromPostgresKeepsPartialOverseasCountAcrossRegisterEdits() throws Exception {
        String url = System.getProperty("smartstock.variants.test.jdbc", "");
        assumeTrue(!url.isBlank());
        try (var c = DriverManager.getConnection(url, System.getProperty("smartstock.variants.test.user", "variant_test"), "")) {
            c.setAutoCommit(false);
            try (var s = c.createStatement()) {
                UUID device = UUID.randomUUID();
                s.execute("""
                        INSERT INTO locations(location_id,name,receipt_store_code) VALUES (9542,'Draft test','DT42');
                        INSERT INTO users(user_id,username,full_name,role_id) VALUES (9542,'draft-test','Draft Tester',1);
                        INSERT INTO devices(device_id,installation_id) VALUES ('%1$s','%1$s');
                        INSERT INTO cash_drawers(cash_drawer_id,location_id,drawer_name) VALUES (9542,9542,'Test');
                        INSERT INTO cash_drawer_device_assignments(cash_drawer_id,location_id,device_id)
                            VALUES (9542,9542,'%1$s');
                        INSERT INTO cash_drawer_sessions(cash_drawer_session_id,cash_drawer_id,location_id,device_id,
                            drawer_name,opening_cash,current_cashier_user_id,status,handles_overseas_cash)
                            VALUES (9542,9542,9542,'%1$s','Test',0,9542,'OPEN',true);
                        """.formatted(device));
                var gson = LanJson.create();
                var overseas = Map.of("5000", 2, "100", 0);
                for (int revision = 0; revision < 2; revision++) {
                    var request = new LanApiClient.DrawerDraftRequest(9542, revision, "COUNT_EDIT",
                            Map.of("5000", revision), Map.of(), BigDecimal.valueOf(5000L * revision),
                            BigDecimal.ZERO, BigDecimal.ZERO, false, null, overseas);
                    JsonObject body = gson.toJsonTree(request).getAsJsonObject();
                    if (revision == 1) body.remove("overseasDenominationCounts");
                    CashDrawerCountHistoryService.save(c, body, 9542, device, "Test", 9542, "Draft Tester");
                }
                var result = CashDrawerCountHistoryService.latest(c, 9542, 9542, device, 9542);
                var restored = gson.fromJson(gson.toJsonTree(result.get("draft")), LanApiClient.DrawerCountDraft.class);
                assertEquals(2, restored.revisionNo());
                assertEquals(overseas, restored.overseasDenominationCounts());
                assertEquals(Map.of("5000", 1), restored.denominationCounts());
                JsonObject clear = new JsonObject();
                clear.addProperty("sessionId", 9542);
                clear.addProperty("expectedRevision", 2);
                clear.add("overseasDenominationCounts", new JsonObject());
                var saved = CashDrawerCountHistoryService.save(c, clear, 9542, device, "Test", 9542, "Draft Tester");
                assertTrue(((CashDrawerCountHistoryService.Draft) saved.get("draft")).overseasDenominationCounts().isEmpty());
                assertThrows(CashDrawerCountHistoryService.Conflict.class, () ->
                        CashDrawerCountHistoryService.save(c, clear, 9542, device, "Test", 9542, "Draft Tester"));
                var close = JsonParser.parseString("""
                        {"sessionId":9542,"countedCash":100,"complete":true,"denominationCounts":{"100":1},
                         "floatCounts":{"100":0},"floatTotal":0,"cashInHand":100,"overseasCounted":501,
                         "overseasReason":"Recount","overseasDenominationCounts":{"5000":0,"2000":0,
                         "1000":0,"500":1,"100":0,"50":0,"20":0}}
                        """).getAsJsonObject();
                assertThrows(java.sql.SQLException.class, () -> OverseasCashService.prepareClose(c, 9542, close));
                close.addProperty("overseasCounted", 500);
                var response = LanCashDrawerService.close(c, close, 9542, "Draft Tester", device, "Test", 9542);
                var closed = gson.fromJson(gson.toJsonTree(response), LanApiClient.CashDrawerCloseResult.class);
                assertEquals(500, closed.session().overseasCash().counted().intValueExact());
                assertEquals(100, closed.session().countedCash().intValueExact());
                var history = CashDrawerCountHistoryService.history(c, 9542, 9542, 9542);
                var events = gson.fromJson(gson.toJsonTree(history.get("events")), LanApiClient.DrawerCountEvent[].class);
                var last = events[events.length - 1];
                assertEquals("CLOSE", last.eventType());
                assertEquals(1, last.overseasDenominationCounts().get("500"));
                assertEquals(Map.of("100", 1), last.denominationCounts());
                assertEquals(500, last.overseasCounted().intValueExact());
                assertEquals("Recount", last.overseasReason());
                assertNull(events[1].overseasCounted());
                assertNull(events[1].overseasExpected());
            } finally {
                c.rollback();
            }
        }
    }
}
