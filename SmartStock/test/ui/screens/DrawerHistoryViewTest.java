package ui.screens;

import org.junit.jupiter.api.Test;
import services.BalanceSheetService.DrawerHistoryOption;
import services.BalanceSheetService.SheetLine;
import services.LanApiClient.DrawerCountEvent;

import javax.swing.*;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DrawerHistoryViewTest {
    @Test void olderSheetsResolveTheClickedAmountAndRepeatedAmountsInOrder() {
        String label = "POS-01 / DRAW 1 CIH";
        var first = new DrawerHistoryOption(170, label, new BigDecimal("63960.00"), false);
        var second = new DrawerHistoryOption(172, label, new BigDecimal("46680.00"), false);
        var rows = List.of(new SheetLine(label, new BigDecimal("63960")),
                new SheetLine("POS-05 / DRAW 2 CIH", second.amount()), new SheetLine(label, second.amount()));
        assertEquals(first, DrawerHistory.resolveLegacyRow(rows, 0, List.of(second, first)));
        assertEquals(second, DrawerHistory.resolveLegacyRow(rows, 2, List.of(second, first)));
        var third = new DrawerHistoryOption(175, label, first.amount(), false);
        assertEquals(third, DrawerHistory.resolveLegacyRow(List.of(rows.get(0), rows.get(0)), 1, List.of(first, third)));
        assertNull(DrawerHistory.resolveLegacyRow(rows, 0, List.of(first, third)));
    }

    static DrawerCountEvent event(int n, String type, String reason) {
        return new DrawerCountEvent(n, type, Map.of("5000",2,"2000",1,"1000",24,"500",1,"100",45,"50",0,"20",43),
                Map.of("20",40,"100",42,"1000",15), BigDecimal.valueOf(41860), BigDecimal.valueOf(20000),
                BigDecimal.valueOf(21860), BigDecimal.valueOf(41860), true, reason,
                n < 26 ? "Seeneraine Haimchand" : "Tereza Ragnauth","POS-05",
                n < 26 ? "2026-12-16T19:45:58.464423Z" : n == 26 ? "2026-12-17T12:11:26Z" : "2026-12-17T12:11:43Z",
                n == 27 ? Map.of("5000",1,"2000",2,"1000",2,"500",1,"100",3,"50",2,"20",5) : null,
                n == 27 ? BigDecimal.valueOf(12000) : null,n == 27 ? BigDecimal.valueOf(12000) : null,null);
    }

    static DrawerHistory example() {
        return new DrawerHistory(new DrawerHistoryOption(169,"POS-05 / DRAW 2 CIH · 2026-12-17 · Tereza",
                BigDecimal.valueOf(21860),false),List.of(event(24,"COUNT_EDIT",null),
                event(25,"HANDOVER","AWAITING_TAKEOVER"),event(26,"HANDOVER","TAKEOVER_ACCEPTED"),
                event(27,"CLOSE",null)), ZoneId.of("America/Guyana"));
    }

    @Test void presentsLocalTimesAndIndependentNoteCounts() {
        var h = example();
        assertEquals("POS-05 / DRAW 2", h.drawer());
        assertEquals("3:45:58 PM", h.when(h.events().get(1),false));
        assertEquals("Handover accepted", DrawerHistory.action(h.events().get(2)));
        assertTrue(DrawerHistory.rows(h.events().get(1),true).isEmpty());
        assertArrayEquals(new String[]{"G$1,000","24","15","9"}, DrawerHistory.rows(h.events().get(3),false).get(2));
        assertArrayEquals(new String[]{"TOTAL","","G$12,000"},DrawerHistory.rows(h.events().get(3),true).get(7));
        assertTrue(h.printHtml().contains("Count edited"));
        assertFalse(h.printHtml().contains("AWAITING_TAKEOVER"));
    }

    @Test void opensOnCloseAndCanInspectHiddenEditsAndEmptyFilters() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = new DrawerHistoryView(example(), null, () -> {});
            assertEquals(3, view.timeline.getSelectedValue());
            assertEquals(3, view.timeline.getModel().getSize());
            view.edits.doClick(0);
            assertEquals(4, view.timeline.getModel().getSize());
            view.filter.setSelectedItem("Handovers");
            assertEquals(2, view.timeline.getModel().getSize());
            view.filter.setSelectedItem("Count edits");
            assertEquals(0, view.timeline.getSelectedValue());
            view.filter.setSelectedItem("Corrections");
            assertTrue(view.timeline.isSelectionEmpty());
            view.filter.setSelectedItem("All events");
            assertEquals(3, view.timeline.getSelectedValue());
        });
    }
}
