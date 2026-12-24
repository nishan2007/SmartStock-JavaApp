package ui.screens;

import org.junit.jupiter.api.Test;
import services.OverseasCashService.DrawerCash;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import services.LanApiClient.DrawerCountDraft;
import services.LanApiClient.DrawerDraftRequest;

import static org.junit.jupiter.api.Assertions.*;

class BalanceDrawViewTest {
    private static final DrawerCash CASH = new DrawerCash(true, BigDecimal.valueOf(12000), null, null);

    @Test void partialDraftRestoresZeroAndBlanksAfterLeavingWithAnActiveEditor() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var first = new BalanceDrawView(new DefaultTableModel(8, 4));
            first.setOverseas(CASH, true, true);
            first.notes.setValueAt(0, 1, 1);
            assertTrue(first.overseasTable.editCellAt(0, 1));
            ((JTextField) first.overseasTable.getEditorComponent()).setText("2");
            assertTrue(first.commitCounts());
            var snapshot = first.notes.snapshot();
            assertEquals(Map.of("5000", 2, "2000", 0), snapshot);
            var reopened = new BalanceDrawView(new DefaultTableModel(8, 4));
            reopened.setOverseas(CASH, true, true);
            reopened.notes.restore(snapshot);
            assertEquals(0, reopened.notes.getValueAt(1, 1));
            assertNull(reopened.notes.getValueAt(2, 1));
            assertEquals(BigDecimal.valueOf(10000), reopened.notes.subtotal());
            assertNull(reopened.notes.confirmedTotal());
            reopened.notes.restore(null);
            assertTrue(reopened.notes.snapshot().isEmpty());
        });
    }

    @Test void immediateReturnUsesSameDraftAndSerializesTheLastEdit() throws Exception {
        long id = 901032;
        try {
            var buffer = DrawerDraftBuffer.forSession(id);
            DrawerDraftBuffer.Writer writer = request -> new DrawerCountDraft(id, request.expectedRevision() + 1,
                    "COUNT_EDIT", request.denominationCounts(), Map.of(), null, null, null, null, false,
                    null, null, null, null, request.overseasDenominationCounts());
            for (int qty : new int[]{1, 2}) {
                buffer.save(new DrawerDraftRequest(id, 4, "COUNT_EDIT", Map.of("5000", 3), Map.of(),
                        null, null, null, false, null, Map.of("5000", qty)), writer);
            }
            var reopened = DrawerDraftBuffer.forSession(id);
            var saved = reopened.writing().get(5, TimeUnit.SECONDS);
            assertEquals(6, saved.revisionNo());
            assertEquals(Map.of("5000", 2), saved.overseasDenominationCounts());
            assertEquals(Map.of("5000", 3), saved.denominationCounts());
        } finally {
            DrawerDraftBuffer.clear(id);
        }
        assertNull(DrawerDraftBuffer.forSession(id).local);
        DrawerDraftBuffer.clear(id);
    }

    @Test void onlyValidCompleteNoteCountsCanBeSubmitted() {
        var notes = new OverseasNoteCount();
        int[] quantities = {1, 2, 2, 1, 3, 2, 5};
        for (int row = 0; row < quantities.length; row++) {
            assertNull(notes.confirmedTotal());
            notes.setValueAt(quantities[row], row, 1);
        }
        assertEquals(CASH.expected(), notes.confirmedTotal());
        assertFalse(notes.isCellEditable(7, 1));
        assertFalse(notes.isCellEditable(0, 2));
        for (String invalid : new String[]{"-1", "1.5", "x", "2147483648", ""}) {
            notes.setValueAt(invalid, 3, 1);
            assertNull(notes.confirmedTotal());
        }
        notes.reset(true);
        assertEquals(BigDecimal.ZERO, notes.confirmedTotal());
    }

    @Test void lastEditCountsAndOnlySameSessionRefreshKeepsIt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = new BalanceDrawView(new DefaultTableModel(8, 4));
            view.setOverseas(CASH, true, true);
            view.notes.reset(true);
            assertTrue(view.overseasTable.editCellAt(0, 1));
            ((JTextField) view.overseasTable.getEditorComponent()).setText("3");
            assertTrue(view.commitCounts());
            assertEquals(BigDecimal.valueOf(15000), view.notes.confirmedTotal());
            assertNull(view.denominationTable.getValueAt(0, 1));
            view.overseasReasonField.setText("Recounted");
            view.setOverseas(CASH, false, true);
            assertEquals(BigDecimal.valueOf(15000), view.notes.confirmedTotal());
            assertEquals("Recounted", view.overseasReasonField.getText());
            view.setOverseas(CASH, true, true);
            assertNull(view.notes.confirmedTotal());
            assertEquals("", view.overseasReasonField.getText());
        });
    }

    @Test void desktopCountersFitAndRegisterExpandsWhenOverseasIsOff() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = new BalanceDrawView(new DefaultTableModel(8, 4));
            view.showSession(true);
            for (var size : new Dimension[]{new Dimension(1920, 1000), new Dimension(1366, 680)}) {
                view.setSize(size);
                view.setOverseas(CASH, true, true);
                layoutView(view);
                int width = view.denominationTable.getWidth();
                assertTrue(width > 600);
                assertTrue(view.overseasTable.getWidth() > 500);
                assertTrue(view.overseasReasonField.getWidth() > 200);
                assertTrue(view.closeButton.getWidth() >= view.closeButton.getPreferredSize().width);
                view.setOverseas(null, true, false);
                layoutView(view);
                assertTrue(view.denominationTable.getWidth() > width + 500);
            }
        });
    }

    private static void layoutView(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents()) {
            if (child.isVisible() && child instanceof Container container) layoutView(container);
        }
    }
}
