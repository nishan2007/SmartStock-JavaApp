package ui.screens;

import org.junit.jupiter.api.Test;
import services.BalanceSheetService;
import services.BalanceSheetService.BankTransactionLine;
import services.BalanceSheetService.ChequeDepositOption;
import services.BalanceSheetService.SheetLine;
import services.LanJson;
import services.OverseasCashService;

import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class BalanceSheetViewTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 15);

    private static SheetLine line(String name, long amount) {
        return new SheetLine(name, BigDecimal.valueOf(amount));
    }

    static BalanceSheetService.BalanceSheet report(boolean saved) {
        var overseas = new OverseasCashService.FundReport(new BigDecimal("15000"), new BigDecimal("42000"),
                new BigDecimal("5000"), new BigDecimal("52000"), List.of(
                new OverseasCashService.FundLine(DAY.toString(), "Order OS-2407", new BigDecimal("42000"), null),
                new OverseasCashService.FundLine(DAY.toString(), "Courier fees", null, new BigDecimal("5000"))));
        return new BalanceSheetService.BalanceSheet(saved ? 17L : null, DAY, DAY, DAY.atTime(17,0), "Sample", "Closed",
                List.of(line("POS CASH", 120000), line("ORDER CASH", 15000), line("OTHER CASH", 5000)),
                List.of(line("Harbour Trading", 18000), line("M. James", 7500)),
                List.of(line("City Couriers · Delivery", 6000), line("Office Mart · Supplies", 4000)),
                List.of(line("Atlantic Paper", 12000), line("Linden Freight", 3500)),
                List.of(line("Main register", 90000), line("Counter 2", 50000)),
                List.of(line("Till A", 120000)), List.of(line("Till B", 15000)), List.of(), List.of(),
                List.of(new BankTransactionLine("Transfer received", "RECEIVED", new BigDecimal("32000")),
                        new BankTransactionLine("Supplier transfer", "PAID", new BigDecimal("32000"))),
                List.of(new ChequeDepositOption("SALE","1",DAY.atTime(12,0),"POS", "Kingston Books",
                        "00451", new BigDecimal("15000"))),
                List.of(line("All cash sales and orders match", 0)), new BigDecimal("140000"),
                new BigDecimal("25000"), new BigDecimal("140000"), new BigDecimal("25500"),
                new BigDecimal("10000"), new BigDecimal("15500"), new BigDecimal("155000"), overseas);
    }

    static BalanceSheetView sample() {
        BalanceSheetView view = new BalanceSheetView(new JLabel("Saved"));
        view.fromField.setText(DAY.toString());
        view.toField.setText(DAY.toString());
        view.renderSheet(report(false), false);
        view.statusLabel.setText("Current draft for " + DAY + " to " + DAY);
        view.cfCheckerTable.setValueAt(30, 0, 1);
        view.cfCheckerTable.setValueAt(2, 1, 1);
        view.cfCheckerTable.setValueAt(1, 2, 1);
        view.overseasCashChecker.countTable().setValueAt(10, 0, 1);
        view.overseasCashChecker.countTable().setValueAt(1, 1, 1);
        return view;
    }

    private static Stream<Component> visible(Component c) {
        if (!c.isVisible()) return Stream.empty();
        if (!(c instanceof Container parent)) return Stream.of(c);
        return Stream.concat(Stream.of(c), Stream.of(parent.getComponents()).flatMap(BalanceSheetViewTest::visible));
    }

    private static void tab(BalanceSheetView view, String title) {
        visible(view).filter(c -> c instanceof JButton b && title.equals(b.getText()))
                .map(JButton.class::cast).findFirst().orElseThrow().doClick(0);
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents()) {
            if (child.isVisible() && child instanceof Container container) layout(container);
        }
    }

    private static boolean hasLabel(BalanceSheetView view, String text) {
        return visible(view).anyMatch(component -> component instanceof JLabel label && text.equals(label.getText()));
    }

    @Test void navigationKeepsExpenseEntryInAccountsAndCommitsActiveCashEdits() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = sample();
            assertTrue(visible(view).anyMatch(c -> c == view.submit));
            assertFalse(visible(view).anyMatch(c -> c == view.addExpense));
            assertEquals("G$155,000",view.cfCheckerTable.getValueAt(7,2));
            assertTrue(view.cfCheckerTable.editCellAt(2,1));
            ((JTextField)view.cfCheckerTable.getEditorComponent()).setText("0");
            tab(view, "Accounts");
            assertTrue(visible(view).anyMatch(c -> c == view.addExpense && c.isEnabled()));
            assertEquals("G$154,000",view.cfCheckerTable.getValueAt(7,2));
            assertTrue(visible(view).anyMatch(c -> c instanceof JLabel l && "G$114,500".equals(l.getText())));
            tab(view, "Banking");
            assertTrue(visible(view).anyMatch(c -> c == view.deposit));
            tab(view, "Overseas Shopping");
            assertTrue(visible(view).anyMatch(c -> c == view.overseasWithdrawalButton));
            assertEquals(52000, view.overseasCashChecker.submission().get("expected").getAsInt());
            tab(view, "Back to overview");
            assertTrue(visible(view).anyMatch(c -> c instanceof JLabel l && "Short by G$1,000".equals(l.getText())));
        });
    }

    @Test void liveRefreshPreservesInputsAndSavedReportsAreReadOnly() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = sample();
            view.draftNotes.setText("Recounted");
            view.overseasCashChecker.reasonField().setText("Checked");
            assertTrue(view.cfCheckerTable.editCellAt(1, 1));
            ((JTextField) view.cfCheckerTable.getEditorComponent()).setText("3");
            view.renderSheet(report(false), true);
            assertTrue(view.cfCheckerTable.isEditing());
            assertTrue(view.finishCounts());
            assertEquals("G$157,000", view.cfCheckerTable.getValueAt(7, 2));
            assertEquals("Recounted", view.draftNotes.getText());
            assertEquals("Checked", view.overseasCashChecker.reasonField().getText());
            assertEquals(10, view.overseasCashChecker.countTable().getValueAt(0,1));
            assertEquals(30, view.cfCheckerTable.getValueAt(0,1));
            view.renderSheet(report(true), false);
            assertEquals("Closed", view.draftNotes.getText());
            assertFalse(view.draftNotes.isEditable());
            assertFalse(view.cfCheckerTable.isEnabled());
            assertFalse(view.overseasCashChecker.reasonField().isEditable());
            for (JButton action : List.of(view.addExpense, view.deleteExpense, view.pay, view.addPayable,
                    view.deletePayable, view.addIncome, view.deleteIncome, view.submit, view.match,
                    view.overseasWithdrawalButton, view.deposit, view.drafts)) {
                assertFalse(action.isEnabled(), action.getText());
            }
            assertTrue(view.current.isVisible());
            assertTrue(visible(view).anyMatch(c -> c == view.printSaved && c.isEnabled()));
            assertFalse(hasLabel(view, "Cash balanced"));
            assertFalse(visible(view).anyMatch(c -> c == view.cfCheckerTable));
            tab(view, "Accounts");
            assertFalse(visible(view).anyMatch(c -> c == view.addExpense));
            view.renderSheet(report(false), false);
            assertTrue(view.addExpense.isEnabled());
            assertTrue(view.submit.isVisible());
        });
    }

    @Test void closingBalanceIncludesReportedAdjustmentsAndSavedOverseasCountsStaySeparate() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var json = LanJson.create();
            var response = json.toJsonTree(report(true)).getAsJsonObject();
            response.addProperty("balanceCf", 158500);
            var overseas = response.getAsJsonObject("overseasCash");
            var check = new OverseasCashService.CashVerification(new BigDecimal("52000"), new BigDecimal("50000"),
                    new BigDecimal("-2000"), java.util.Map.of("5000", 10), "Missing note", "Tester", DAY.toString());
            overseas.add("verification", json.toJsonTree(check));
            var view = sample();
            view.renderSheet(json.fromJson(response, BalanceSheetService.BalanceSheet.class), false);
            assertTrue(hasLabel(view, "Transfers and adjustments"));
            assertTrue(hasLabel(view, "G$3,500"));
            assertTrue(hasLabel(view, "G$158,500"));
            assertTrue(hasLabel(view, "No denomination count stored with this submission."));
            tab(view, "Overseas Shopping");
            assertFalse(view.overseasCashChecker.countTable().isCellEditable(0, 1));
            assertEquals(10, view.overseasCashChecker.countTable().getValueAt(0, 1));
            assertEquals("Missing note", view.overseasCashChecker.reasonField().getText());
            assertFalse(view.overseasCashChecker.reasonField().isEditable());
            assertFalse(visible(view).anyMatch(c -> c == view.overseasWithdrawalButton));
            tab(view, "Back to overview");
            assertFalse(hasLabel(view, "Cash balanced"));
        });
    }

    @Test void invalidQuantitiesCannotLookBalancedAndOverseasDiscrepanciesNeedAReason() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = sample();
            assertTrue(hasLabel(view, "Cash balanced"));
            for (String invalid : List.of("-1", "1.5", "invalid", "2147483648")) {
                view.cfCheckerTable.setValueAt(invalid, 4, 1);
                assertFalse(view.hasValidCount());
                assertFalse(hasLabel(view, "Cash balanced"));
                assertEquals("Invalid quantity", view.cfCheckerTable.getValueAt(4, 2));
                assertEquals("—", view.cfCheckerTable.getValueAt(7, 2));
            }
            view.cfCheckerTable.setValueAt(2, 4, 1);
            assertTrue(view.hasValidCount());
            assertTrue(hasLabel(view, "Over by G$200"));
            tab(view, "Overseas Shopping");
            var overseas = view.overseasCashChecker;
            overseas.countTable().setValueAt(-1, 0, 1);
            assertThrows(IllegalArgumentException.class, overseas::submission);
            overseas.countTable().setValueAt(9, 0, 1);
            assertThrows(IllegalArgumentException.class, overseas::submission);
            overseas.reasonField().setText("Recounted twice");
            var payload = overseas.submission();
            assertEquals(9, payload.getAsJsonObject("denominations").get("5000").getAsInt());
            assertEquals("Recounted twice", payload.get("reason").getAsString());
            tab(view, "Overview");
            assertTrue(hasLabel(view, "Over by G$200"));
        });
    }

    @Test void switchingReportsSuspendsMutationsUntilTheNewReportLoads() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = sample();
            view.showLoadingState("Opening a different sheet");
            assertFalse(view.submit.isEnabled());
            assertFalse(view.addExpense.isEnabled());
            assertFalse(view.deposit.isEnabled());
            assertFalse(view.overseasWithdrawalButton.isEnabled());
            assertFalse(view.draftNotes.isEditable());
            assertFalse(hasLabel(view, "Cash balanced"));
            view.showLoadFailure("Refresh to retry");
            assertTrue(view.refresh.isEnabled());
            assertTrue(hasLabel(view, "Refresh to retry"));
            assertFalse(view.submit.isEnabled());
            view.renderSheet(report(false), false);
            assertTrue(view.submit.isEnabled());
            assertTrue(view.overseasCashChecker.reasonField().isEditable());
        });
    }

    @Test void desktopActionsFitAfterResizingAndLogoChanges() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = sample();
            view.addNotify();
            try {
                for (Dimension size : List.of(new Dimension(1280, 600), new Dimension(1920, 960),
                        new Dimension(1024, 660), new Dimension(1366, 768))) {
                    view.setSize(size);
                    view.title.setIcon(size.width == 1366 ? null : new ImageIcon(
                            new java.awt.image.BufferedImage(108, 42, java.awt.image.BufferedImage.TYPE_INT_ARGB)));
                    for (String page : List.of("Overview", "Accounts", "Banking", "Overseas Shopping")) {
                        tab(view, page);
                        // Allow the viewport extents and wrapped header height to settle without a display server.
                        for (int pass = 0; pass < 4; pass++) layout(view);
                        visible(view).filter(c -> c instanceof JButton b && !b.getText().isBlank()).forEach(c -> {
                            Rectangle bounds = SwingUtilities.convertRectangle(c.getParent(), c.getBounds(), view);
                            String caption = ((JButton) c).getText();
                            assertTrue(new Rectangle(size).contains(bounds), caption + " " + bounds + " on " + size);
                            assertTrue(c.getWidth() >= c.getPreferredSize().width, caption);
                            assertFalse(caption.contains("Recover Legacy Cash"));
                        });
                        if (page.equals("Overview")) {
                            JTable table = view.cfCheckerTable;
                            assertTrue(table.getVisibleRect().contains(table.getCellRect(7, 2, false)),
                                    "Counted total must be visible on " + size);
                        }
                    }
                }
            } finally {
                view.removeNotify();
            }
        });
    }
}
