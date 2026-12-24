package services;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class BalanceSheetDrawerSessionTest {
    @Test void identicalDatedRowsRetainDistinctSessionIdsAcrossLan() {
        String label = "POS-01 / DRAW 1 CIH · 2026-12-17 · Alex";
        var row = new ServerBalanceSheetService.SheetLine(label, BigDecimal.TEN);
        var sessions = List.of(
                new ServerBalanceSheetService.DrawerSession(170, label, LocalDate.of(2026,12,17), "Alex", BigDecimal.TEN),
                new ServerBalanceSheetService.DrawerSession(172, label, LocalDate.of(2026,12,17), "Alex", BigDecimal.TEN));
        var lines = ServerBalanceSheetService.datedDrawerLines(List.of(row, row), sessions, true);
        var json = LanJson.create();
        var client = json.fromJson(json.toJson(lines), BalanceSheetService.SheetLine[].class);
        assertEquals(170L, client[0].drawerSessionId());
        assertEquals(172L, client[1].drawerSessionId());
        assertEquals(label, client[1].label());
        assertNull(json.fromJson(json.toJson(row), BalanceSheetService.SheetLine.class).drawerSessionId());
    }

    @Test
    void ambiguousLegacyAmountsAndAlreadyDatedLinesStayUnchanged() {
        String base = "POS-01 / DRAW 1 CIH";
        var first = new ServerBalanceSheetService.DrawerSession(
                1, base, LocalDate.of(2026, 12, 16), "Maya", BigDecimal.TEN);
        var second = new ServerBalanceSheetService.DrawerSession(
                2, base, LocalDate.of(2026, 12, 17), "Alex", BigDecimal.TEN);
        var lines = List.of(new ServerBalanceSheetService.SheetLine(base, BigDecimal.TEN),
                new ServerBalanceSheetService.SheetLine("Other cash sales", BigDecimal.TEN),
                new ServerBalanceSheetService.SheetLine(first.label(), BigDecimal.ONE));
        assertEquals(lines, ServerBalanceSheetService.datedDrawerLines(lines, List.of(first, second), false));
    }

    @Test
    void historyMatchesTheClosingDayAndCashierAndAcceptsLegacyLabels() {
        String base = "POS-01 / DRAW 1 CIH";
        var session = new ServerBalanceSheetService.DrawerSession(
                1, base, LocalDate.of(2026, 12, 17), "  Maya Singh ", BigDecimal.TEN);
        assertEquals(base + " · 2026-12-17 · Maya Singh", session.label());
        assertTrue(session.matches(session.label()));
        assertTrue(session.matches(base));
        assertFalse(session.matches(base + " · 2026-12-16 · Maya Singh"));
        assertFalse(session.matches(base + " · 2026-12-17 · Alex"));
    }

    @Test
    void missingCashierIsExplicit() {
        var session = new ServerBalanceSheetService.DrawerSession(
                2, "POS-05 / DRAW 2 CIH", LocalDate.of(2026, 12, 17), null, BigDecimal.ZERO);
        assertEquals("POS-05 / DRAW 2 CIH · 2026-12-17 · Unknown cashier", session.label());
    }
}
