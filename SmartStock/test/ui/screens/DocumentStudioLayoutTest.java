package ui.screens;

import org.junit.jupiter.api.Test;
import services.QuotationInvoiceViewService;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DocumentStudioLayoutTest {
    @Test void quotationProgressFollowsSortedRowsWithoutIncreasingHeight() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var model = Quotations.quotationModel();
            Quotations.addQuotationRow(model, new QuotationInvoiceViewService.QuotationSummary(
                    1, "Q-2", "A", "ACCEPTED", null, BigDecimal.TEN, null, "PAID", "DELIVERED"));
            Quotations.addQuotationRow(model, new QuotationInvoiceViewService.QuotationSummary(
                    2, "Q-1", "B", "ACCEPTED", null, BigDecimal.TEN, null, "PARTIAL", "PARTIALLY_DELIVERED"));
            JTable table = new JTable(model);
            table.setAutoCreateRowSorter(true);
            table.getRowSorter().toggleSortOrder(1);
            SalesDocumentWorkspace.create(null, table, new JPanel(), "QUOTATION");
            assertEquals(38, table.getRowHeight());
            assertEquals("Status", table.getColumnName(3));
            assertEquals("Payment", table.getColumnName(4));
            assertEquals("Delivery", table.getColumnName(5));
            for (int index = 3; index <= 5; index++) {
                var column = table.getColumnModel().getColumn(index);
                column.setWidth(column.getMinWidth());
                JPanel cell = (JPanel) table.prepareRenderer(column.getCellRenderer(), 0, index);
                JLabel badge = (JLabel) cell.getComponent(0);
                assertEquals(List.of("Accepted", "Part paid", "Part delivered").get(index - 3), badge.getText());
                assertTrue(cell.getVisibleRect().contains(badge.getBounds()));
            }
            assertEquals("COMPLETED", table.getValueAt(1, 3));
            assertEquals("PAID", table.getValueAt(1, 4));
            assertEquals("DELIVERED", table.getValueAt(1, 5));
        });
    }

    @Test void invoiceProgressUsesOneRowAndPreservesDetailStatus() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var model = Quotations.readOnlyModel("ID", "Invoice #", "Customer", "Status", "Payment", "Balance", "Quotation #");
            model.addRow(new Object[]{1L, "I-1", "A", "OPEN", "PAID", BigDecimal.ZERO, "Q-1"});
            JTable table = new JTable(model);
            SalesDocumentWorkspace.create(null, table, new JPanel(), "INVOICE");
            assertEquals(38, table.getRowHeight());
            assertEquals("Payment", table.getColumnModel().getColumn(3).getHeaderValue());
            assertEquals("Delivery", table.getColumnModel().getColumn(4).getHeaderValue());
            assertEquals("Status", model.getColumnName(3));
            assertEquals("PAID", table.getValueAt(0, 3));
            JPanel cell = (JPanel) table.prepareRenderer(table.getCellRenderer(0, 4), 0, 4);
            assertEquals("Undelivered", ((JLabel) cell.getComponent(0)).getText());
        });
    }

    @Test void selectedQuotationStatusControlsIssueAndAcceptance() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var model = Quotations.readOnlyModel("ID", "Quotation #", "Customer", "Status");
            model.addRow(new Object[]{1L, "Q-1", "Harbour", "DRAFT"});
            model.addRow(new Object[]{2L, "Q-2", "Harbour", "ISSUED"});
            model.addRow(new Object[]{3L, "Q-3", "Harbour", "ACCEPTED"});
            JTable table = new JTable(model);
            table.setAutoCreateRowSorter(true);
            table.getRowSorter().toggleSortOrder(3);
            JButton issue = new JButton();
            JButton accept = new JButton();
            Quotations.updateQuotationActions(table, issue, accept);

            assertFalse(issue.isEnabled());
            assertFalse(accept.isEnabled());
            int draft = table.convertRowIndexToView(0);
            table.setRowSelectionInterval(draft, draft);
            assertTrue(issue.isEnabled());
            assertFalse(accept.isEnabled());
            int issued = table.convertRowIndexToView(1);
            table.setRowSelectionInterval(issued, issued);
            assertFalse(issue.isEnabled());
            assertTrue(accept.isEnabled());
            int accepted = table.convertRowIndexToView(2);
            table.setRowSelectionInterval(accepted, accepted);
            assertFalse(issue.isEnabled());
            assertFalse(accept.isEnabled());
        });
    }

    @Test void statusLabelsHaveVisibleBoundsInTheDocumentList() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = new JTable(Quotations.readOnlyModel("Document", "Status"));
            ((DefaultTableModel)table.getModel()).addRow(new Object[]{"QT-42", "ACCEPTED"});
            DocumentStudio.table(table); table.setSize(400, 100); table.doLayout();
            Component rendered = table.prepareRenderer(table.getCellRenderer(0, 1), 0, 1);
            JLabel status = find((Container)rendered, JLabel.class, label -> label.getText().equals("Accepted"));
            assertNotNull(status); assertTrue(status.getWidth() > 0); assertTrue(status.getHeight() > 0);
        });
    }

    @Test void quotationAndInvoiceStatusesHaveDistinctColorsAndReadableLabels() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            List<String> values = List.of("Draft", "Issued", "Accepted", "Expired", "Cancelled", "Superseded",
                    "Open", "Partially delivered", "Delivered", "Unpaid", "Partial", "Paid");
            var colors = new java.util.HashSet<Color>();
            for (String value : values) {
                JLabel badge = DocumentStudio.statusBadge(value.toUpperCase(java.util.Locale.ROOT).replace(' ', '_'), true);
                assertEquals(value, badge.getText());
                assertTrue(colors.add(badge.getBackground()), value);
            }
        });
    }

    @Test void quotationFiltersReflowWithoutLosingTheirValues() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTextField customer = new JTextField("Harbour");
            JTextField quotation = new JTextField("000014");
            JPanel filters = SalesDocumentWorkspace.quotationFilters(customer, quotation);
            filters.setSize(500, 90);
            for (var listener : filters.getComponentListeners()) listener.componentResized(null);
            filters.doLayout();
            assertEquals(filters.getComponent(0).getY(), filters.getComponent(1).getY());
            filters.setSize(360, 120);
            for (var listener : filters.getComponentListeners()) listener.componentResized(null);
            filters.doLayout();
            assertTrue(filters.getComponent(1).getY() > filters.getComponent(0).getY());
            assertEquals("Harbour", customer.getText());
            assertEquals("000014", quotation.getText());
        });
    }
    private static <T extends Component> T find(Container root, Class<T> kind, java.util.function.Predicate<T> test) {
        for (Component child : root.getComponents()) {
            if (kind.isInstance(child) && test.test(kind.cast(child))) return kind.cast(child);
            if (child instanceof Container container) { T found = find(container, kind, test); if (found != null) return found; }
        }
        return null;
    }

    @Test void compactLineTablePreservesStoredColumnsAndDoesNotAllowEditingDerivedAmounts() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            DefaultTableModel model = new DefaultTableModel(new String[]{"ID", "Item", "SKU", "Qty", "Unit", "Discount", "Delivery", "Notes", "Original", "Reason", "Approver", "Approver name", "Token", "Custom"}, 0);
            model.addRow(new Object[]{7, "Boots", "SB-1", 10, new BigDecimal("3500"), new BigDecimal("10"), "PICKUP", "", new BigDecimal("3500"), null, null, null, null, null});
            JTable table = Quotations.QuotationEditor.studioLineTable(model);
            assertEquals(6, table.getColumnCount());
            assertEquals(List.of("Item", "Type", "Qty", "Rate", "Discount %", "Amount"),
                    java.util.stream.IntStream.range(0, table.getColumnCount()).mapToObj(i -> table.getColumnModel().getColumn(i).getHeaderValue().toString()).toList());
            assertFalse(table.isCellEditable(0, 1)); assertFalse(table.isCellEditable(0, 5));
            assertTrue(table.isCellEditable(0, 2)); table.setValueAt(3, 0, 2);
            assertEquals(3, model.getValueAt(0, 3)); assertEquals(new BigDecimal("3500"), model.getValueAt(0, 4));
            JLabel amount = (JLabel)table.prepareRenderer(table.getCellRenderer(0, 5), 0, 5);
            assertEquals(utils.CurrencyFormatter.format(new BigDecimal("9450")), amount.getText());
        });
    }

    @Test void templateButtonsStayBoundToTheExistingTemplateSelection() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JComboBox<String> selection = new JComboBox<>(new String[]{"Grid", "Compact"});
            JComponent controls = DocumentStudio.templateSwitch(selection);
            JButton compact = find(controls, JButton.class, b -> b.getText().equals("Compact"));
            assertNotNull(compact); compact.doClick(); assertEquals(1, selection.getSelectedIndex());
            selection.setEnabled(false); assertFalse(compact.isEnabled());
        });
    }

    @Test void formViewportFitsItsAvailableWidthRatherThanClippingTheVariantColumn() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JComponent form = DocumentStudio.topAligned(DocumentStudio.row(
                    DocumentStudio.field("Item", new JTextField("Long item name")),
                    DocumentStudio.field("Variant", new JTextField("Large / Yellow"))));
            assertTrue(((Scrollable)form).getScrollableTracksViewportWidth());
        });
    }

    @Test void invoiceWorkspaceShowsOnlyItsPaymentsAndRetainsExistingActionHandlers() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable invoices = new JTable(Quotations.readOnlyModel("ID", "Invoice", "Customer"));
            ((DefaultTableModel)invoices.getModel()).addRow(new Object[]{42L, "INV-42", "Harbour"});
            AtomicInteger clicks = new AtomicInteger();
            JButton original = new JButton("Process Payment"); original.addActionListener(e -> clicks.incrementAndGet());
            InvoiceFulfillmentPanel panel = new InvoiceFulfillmentPanel(null, invoices, new JPanel(), List.of(original));
            invoices.setRowSelectionInterval(0, 0);
            panel.applySnapshot(new InvoiceFulfillmentPanel.Snapshot(
                    new QuotationInvoiceViewService.InvoiceFinancials(42, "INV-42", BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("9"), BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.TEN, 7, "Harbour", false),
                    List.of(new QuotationInvoiceViewService.PaymentSummary(1, 7, "INV-42", "Harbour", BigDecimal.ONE, "CASH", "", "", "2026-11-23"),
                            new QuotationInvoiceViewService.PaymentSummary(2, 8, "INV-43", "Other", BigDecimal.TEN, "CARD", "", "", "2026-11-23"),
                            new QuotationInvoiceViewService.PaymentSummary(3, 7, "INV-42", "Harbour", BigDecimal.TEN, "CASH", "", "", "2026-11-23", "CANCELLED")), List.of()));
            JTable payments = find(panel, JTable.class, t -> "Date".equals(t.getColumnName(0)));
            assertNotNull(payments); assertEquals(2, payments.getRowCount()); assertEquals("CASH", payments.getValueAt(0, 1));
            assertEquals("Status", payments.getColumnName(3));
            assertEquals("POSTED", payments.getValueAt(0, 3));
            Component cancelled = payments.prepareRenderer(payments.getCellRenderer(1, 3), 1, 3);
            assertNotNull(find((Container)cancelled, JLabel.class, label -> label.getText().equals("Cancelled")));
            JButton action = find(panel, JButton.class, b -> b.getText().equals("Record payment"));
            assertNotNull(action); action.doClick(); assertEquals(1, clicks.get());
            JButton back = find(panel, JButton.class, b -> b.getText().equals("Back to invoices"));
            assertNotNull(back); back.doClick(); assertEquals(-1, invoices.getSelectedRow());
        });
    }
}
