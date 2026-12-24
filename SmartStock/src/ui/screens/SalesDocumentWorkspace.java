package ui.screens;

import ui.components.DocumentWorkspace;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The approved compact search/list surface, with saved documents alongside it. */
final class SalesDocumentWorkspace {
    private SalesDocumentWorkspace() { }
    static Long selectedModelId(JTable table) {
        int selected = table.getSelectedRow();
        if (selected < 0) return null;
        Object value = table.getModel().getValueAt(table.convertRowIndexToModel(selected), 0);
        return value instanceof Number number ? number.longValue() : Long.valueOf(String.valueOf(value));
    }
    static JComponent create(Window owner, JTable table, JPanel actions, String type) {
        return create(owner, table, actions, type, null);
    }

    static JComponent create(Window owner, JTable table, JPanel actions, String type, QuotationDetailPanel.Actions quotationActions) {
        JPanel list = DocumentStudio.surface(new BorderLayout(0, 18));
        list.setBorder(BorderFactory.createEmptyBorder(22, 22, 22, 22));
        JTextField search = new JTextField();
        search.setToolTipText("Document number, customer, status or reference");
        JTextField customer = new JTextField(); customer.setToolTipText("Filter customer name");
        JPanel filters = type == null ? DocumentStudio.field("Search", search)
                : "QUOTATION".equals(type) ? quotationFilters(customer, search)
                : DocumentStudio.stack(DocumentStudio.field("Customer", customer), DocumentStudio.field("Document", search));
        JPanel toolbar = DocumentStudio.surface(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JPopupMenu menu = new JPopupMenu();
        // Retain the original commands and their permission/server-side enforcement.
        List<JButton> commands = new ArrayList<>();
        for (Component component : actions.getComponents()) if (component instanceof JButton button) commands.add(button);
        for (JButton button : commands) {
            boolean primary = button.getText().startsWith("New") || button.getText().equals("Reprint Receipt");
            if (primary || button.getText().equals("Refresh")) {
                DocumentStudio.button(button, primary); toolbar.add(button);
            } else {
                JMenuItem item = new JMenuItem(button.getText()); item.addActionListener(e -> button.doClick());
                button.addPropertyChangeListener("enabled", e -> item.setEnabled(button.isEnabled()));
                item.setEnabled(button.isEnabled()); menu.add(item);
            }
        }
        for (Component component : actions.getComponents()) {
            if (component instanceof JMenu submenu) {
                if (menu.getComponentCount() > 0) menu.addSeparator();
                menu.add(submenu);
            }
        }
        if (menu.getComponentCount() > 0 || quotationActions != null) {
            JButton more = new JButton("Actions"); DocumentStudio.button(more, false);
            more.addActionListener(e -> menu.show(more, 0, more.getHeight())); toolbar.add(more);
        }
        list.add(DocumentStudio.stack(filters, toolbar), BorderLayout.NORTH);
        // Invoice status tracks delivery. Keep the model name for the fulfillment panel.
        if ("INVOICE".equals(type)) table.getColumn("Status").setHeaderValue("Delivery");
        DocumentStudio.table(table, "QUOTATION".equals(type) || "INVOICE".equals(type));
        JScrollPane rows = DocumentStudio.scroll(table); rows.setColumnHeaderView(table.getTableHeader());
        rows.setMinimumSize(new Dimension(280, 160)); list.add(rows, BorderLayout.CENTER);
        DocumentListener listener = new DocumentListener() {
            private void filter() {
                if (table.getRowSorter() instanceof TableRowSorter<?> sorter) {
                    List<RowFilter<Object, Object>> filters = new ArrayList<>();
                    if (!search.getText().isBlank()) filters.add(RowFilter.regexFilter("(?i)" + Pattern.quote(search.getText().trim())));
                    int column = -1;
                    for (int i = 0; i < table.getModel().getColumnCount(); i++) if ("Customer".equals(table.getModel().getColumnName(i))) column = i;
                    if (column >= 0 && !customer.getText().isBlank()) filters.add(RowFilter.regexFilter("(?i)" + Pattern.quote(customer.getText().trim()), column));
                    sorter.setRowFilter(filters.isEmpty() ? null : RowFilter.andFilter(filters));
                }
            }
            public void insertUpdate(DocumentEvent e) { filter(); }
            public void removeUpdate(DocumentEvent e) { filter(); }
            public void changedUpdate(DocumentEvent e) { filter(); }
        };
        search.getDocument().addDocumentListener(listener); customer.getDocument().addDocumentListener(listener);
        if (type == null) { DocumentStudio.finish(list); return list; }
        if (table.getColumnModel().getColumnCount() > 0 && table.getColumnModel().getColumn(0).getModelIndex() == 0)
            table.removeColumn(table.getColumnModel().getColumn(0));
        // Operational detail columns remain available in the printout and Actions menu.
        int[] visible = "QUOTATION".equals(type) ? new int[]{1, 2, 5, 3, 6, 7}
                : "INVOICE".equals(type) ? new int[]{1, 2, 5, 4, 3}
                : "DELIVERY_BILL".equals(type) ? new int[]{1, 3, 4, 6} : null;
        if (visible != null) {
            for (int i = table.getColumnCount() - 1; i >= 0; i--) {
                int index = table.getColumnModel().getColumn(i).getModelIndex();
                boolean keep = false; for (int value : visible) if (value == index) keep = true;
                if (!keep) table.removeColumn(table.getColumnModel().getColumn(i));
            }
            for (int i = 0; i < visible.length; i++) table.moveColumn(table.convertColumnIndexToView(visible[i]), i);
            table.getColumnModel().getColumn(0).setPreferredWidth(160);
            table.getColumnModel().getColumn(0).setMinWidth(150);
            table.getColumnModel().getColumn(1).setPreferredWidth(190);
            table.getColumnModel().getColumn(1).setMinWidth(140);
            table.getColumnModel().getColumn(2).setMinWidth(90);
            table.getColumnModel().getColumn(3).setMinWidth(90);
            if ("QUOTATION".equals(type)) {
                table.getColumnModel().getColumn(1).setMinWidth(110);
                table.getColumnModel().getColumn(2).setMinWidth(80);
                int statusWidth = DocumentStudio.statusBadge("SUPERSEDED", true).getPreferredSize().width + 16;
                table.getColumnModel().getColumn(3).setMinWidth(Math.max(90, statusWidth));
                keepQuotationNumbersVisible(table, rows);
            }
        }
        SalesDocumentPanel preview = new SalesDocumentPanel(owner);
        QuotationDetailPanel quotation = quotationActions == null ? null
                : new QuotationDetailPanel((JFrame) owner, table, list, preview, quotationActions);
        if (quotation != null) {
            JMenuItem open = new JMenuItem("Open details");
            open.addActionListener(event -> quotation.openSelected());
            menu.insert(open, 0);
            menu.insert(new JPopupMenu.Separator(), 1);
            open.setEnabled(selectedModelId(table) != null);
            table.getSelectionModel().addListSelectionListener(event -> open.setEnabled(selectedModelId(table) != null));
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-quotation");
            table.getActionMap().put("open-quotation", new AbstractAction() {
                @Override public void actionPerformed(ActionEvent event) { quotation.openSelected(); }
            });
            table.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    if (event.getClickCount() != 2 || !SwingUtilities.isLeftMouseButton(event)) return;
                    int row = table.rowAtPoint(event.getPoint());
                    if (row < 0) return;
                    table.setRowSelectionInterval(row, row);
                    quotation.openSelected();
                }
            });
        }
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && (quotation == null || !quotation.isOpen())) {
                previewSelection(table, preview, type);
            }
        });
        JComponent details = quotation != null ? quotation
                : "INVOICE".equals(type) ? new InvoiceFulfillmentPanel(owner, table, list, commands) : list;
        DocumentStudio.finish(details);
        return new DocumentWorkspace(details, preview, "QUOTATION".equals(type) ? 0.42 : 0.5);
    }

    static JPanel quotationFilters(JTextField customer, JTextField document) {
        GridLayout layout = new GridLayout(0, 1, 14, 12);
        JPanel filters = DocumentStudio.surface(layout);
        filters.add(DocumentStudio.field("Customer", customer));
        filters.add(DocumentStudio.field("Document", document));
        filters.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                int rows = filters.getWidth() >= 440 ? 1 : 0;
                if (layout.getRows() == rows) return;
                layout.setRows(rows);
                filters.revalidate();
            }
        });
        return filters;
    }

    private static void keepQuotationNumbersVisible(JTable table, JScrollPane scroll) {
        var number = table.getColumnModel().getColumn(table.convertColumnIndexToView(1));
        var pending = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable update = () -> {
            if (!pending.compareAndSet(false, true)) return;
            SwingUtilities.invokeLater(() -> {
                pending.set(false);
                FontMetrics metrics = table.getFontMetrics(table.getFont());
                int width = Math.max(160, metrics.stringWidth("Q-0001-0001-000000") + 20);
                for (int row = 0; row < table.getModel().getRowCount(); row++) {
                    Object value = table.getModel().getValueAt(row, number.getModelIndex());
                    if (value != null) width = Math.max(width, metrics.stringWidth(value.toString()) + 20);
                }
                if (number.getMinWidth() != width) {
                    number.setMinWidth(width);
                    number.setPreferredWidth(width);
                }
                int minimum = 0;
                var columns = table.getColumnModel().getColumns();
                while (columns.hasMoreElements()) minimum += columns.nextElement().getMinWidth();
                int available = scroll.getViewport().getWidth();
                int mode = available > 0 && available < minimum ? JTable.AUTO_RESIZE_OFF : JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS;
                if (table.getAutoResizeMode() != mode) {
                    table.setAutoResizeMode(mode);
                    if (mode == JTable.AUTO_RESIZE_OFF) {
                        columns = table.getColumnModel().getColumns();
                        while (columns.hasMoreElements()) {
                            var column = columns.nextElement();
                            column.setWidth(column.getMinWidth());
                        }
                    }
                }
            });
        };
        table.getModel().addTableModelListener(event -> update.run());
        table.addPropertyChangeListener("font", event -> update.run());
        scroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { update.run(); }
        });
        update.run();
    }

    static void previewSelection(JTable table, SalesDocumentPanel preview, String type) {
        Long id = selectedModelId(table);
        if (id == null) { preview.clear(); return; }
        int modelRow = table.convertRowIndexToModel(table.getSelectedRow());
        preview.showDocument(type, id, String.valueOf(table.getModel().getValueAt(modelRow, 1)));
    }

    static boolean restoreSelection(JTable table, Long id) {
        if (id == null) return false;
        for (int row = 0; row < table.getModel().getRowCount(); row++) {
            Object value = table.getModel().getValueAt(row, 0);
            if (!(value instanceof Number number) || number.longValue() != id) continue;
            int visibleRow = table.convertRowIndexToView(row);
            if (visibleRow >= 0) {
                table.setRowSelectionInterval(visibleRow, visibleRow);
                return true;
            }
            break;
        }
        return false;
    }
}
