package ui.screens;

import services.LanApiClient.CatalogProduct;
import services.LanApiClient.TvAd;
import ui.design.DeckersSwing;
import utils.CurrencyFormatter;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static ui.design.DeckersPalette.*;
import static ui.screens.DeckersTvUi.*;

/** Inventory and running order share the same selection, including temporarily unavailable products. */
final class DeckersTvProducts {
    static final int LIMIT = 200;
    final JPanel browse = row(new BorderLayout(8, 7));
    final JPanel order = row(new BorderLayout(8, 7));
    private final List<Integer> selected = new ArrayList<>();
    private final Set<Integer> included = new HashSet<>();
    private final JTextField search = new JTextField();
    private final JLabel found = hint("");
    private final JLabel position = hint("");
    private final JButton up = icon(Control.UP, "Move up (Alt + Up)");
    private final JButton down = icon(Control.DOWN, "Move down (Alt + Down)");
    private final JButton remove = button("Remove", CORAL);
    private final JButton clear = button("Clear all", CORAL);
    private final Products catalog = new Products(false), queue = new Products(true);
    private final JTable available = table(catalog);
    private final JTable ordered = table(queue);
    private final javax.swing.Timer debounce = new javax.swing.Timer(160, e -> filter());
    private final Consumer<TvAd> preview;
    private final Runnable changed;
    private final Consumer<String> message;
    private Map<Integer, CatalogProduct> products = Map.of();
    private List<Integer> eligible = List.of();
    private boolean editable;

    DeckersTvProducts(Consumer<TvAd> preview, Runnable changed, Consumer<String> message) {
        this.preview = preview;
        this.changed = changed;
        this.message = message;
        browse.setBorder(BorderFactory.createEmptyBorder(8, 6, 5, 6));
        order.setBorder(browse.getBorder());
        var filter = bar();
        DeckersSwing.styleField(search);
        search.setToolTipText("Search by product, brand or SKU");
        search.getAccessibleContext().setAccessibleName("Search by product, brand or SKU");
        var label = DeckersSwing.metaLabel("Find");
        label.setLabelFor(search);
        filter.add(label, BorderLayout.WEST);
        filter.add(search);
        filter.add(found, BorderLayout.EAST);
        filter.setPreferredSize(new Dimension(1, 32));
        debounce.setRepeats(false);
        watch(search, debounce::restart);
        browse.add(filter, BorderLayout.NORTH);
        browse.add(scroll(available));
        queue.rows = selected;
        order.add(scroll(ordered));
        var actions = bar();
        actions.add(position);
        actions.add(group(up, down, remove, clear), BorderLayout.EAST);
        order.add(actions, BorderLayout.SOUTH);
        up.addActionListener(e -> move(-1));
        down.addActionListener(e -> move(1));
        remove.addActionListener(e -> remove());
        clear.addActionListener(e -> {
            if (selected.isEmpty()) return;
            if (JOptionPane.showConfirmDialog(order, "Remove all products from this draft?", "Deckers TV",
                    JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            selected.clear();
            included.clear();
            notifyChange(-1);
        });
        ordered.getSelectionModel().addListSelectionListener(e -> controls());
        shortcut("alt UP", () -> move(-1));
        shortcut("alt DOWN", () -> move(1));
        shortcut("DELETE", this::remove);
        if (!GraphicsEnvironment.isHeadless()) {
            ordered.setDragEnabled(true);
            ordered.setDropMode(DropMode.INSERT_ROWS);
            ordered.setTransferHandler(new Reorder());
        }
    }

    void inventory(List<CatalogProduct> all) {
        products = all.stream().collect(Collectors.toMap(CatalogProduct::productId, p -> p, (a,b) -> a));
        eligible = all.stream().filter(DeckersTvPlayer::eligible).map(CatalogProduct::productId).distinct().toList();
    }

    void select(Collection<Integer> ids) {
        selected.clear();
        included.clear();
        for (int id : ids) if (included.add(id)) selected.add(id);
        search.setText("");
        debounce.stop();
        filter();
        queue.fireTableDataChanged();
        controls();
    }

    List<Integer> ids() { return List.copyOf(selected); }

    List<TvAd> ads() {
        return selected.stream().map(products::get).filter(Objects::nonNull).filter(DeckersTvPlayer::eligible)
                .map(DeckersTvSlide::ad).toList();
    }

    void editable(boolean allowed) {
        editable = allowed;
        controls();
    }

    void stop() { debounce.stop(); }

    private void controls() {
        int row = ordered.getSelectedRow();
        boolean chosen = editable && row >= 0 && row < selected.size();
        up.setEnabled(chosen && row > 0);
        down.setEnabled(chosen && row + 1 < selected.size());
        remove.setEnabled(chosen);
        clear.setEnabled(editable && !selected.isEmpty());
        position.setText(row < 0 ? selected.size() + " selected" : (row + 1) + " of " + selected.size());
    }

    private void shortcut(String key, Runnable action) {
        ordered.getInputMap().put(KeyStroke.getKeyStroke(key), key);
        ordered.getActionMap().put(key, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { action.run(); }
        });
    }

    private void filter() {
        String query = search.getText().strip().toLowerCase(Locale.ROOT);
        String[] words = query.split("\\s+");
        catalog.rows = query.isEmpty() ? eligible : eligible.stream().filter(id -> {
            var item = products.get(id);
            String text = (item.searchableText() + " " + DeckersTvSlide.title(item) + " " + item.brandName()
                    + " " + item.sku()).toLowerCase(Locale.ROOT);
            for (String word : words) if (!text.contains(word)) return false;
            return true;
        }).toList();
        found.setText(catalog.rows.size() + " in stock");
        catalog.fireTableDataChanged();
    }

    private void move(int delta) {
        int from = ordered.getSelectedRow();
        reorder(from, from + delta);
    }

    private void reorder(int from, int to) {
        if (!editable || from < 0 || from >= selected.size() || to < 0 || to >= selected.size() || from == to) return;
        selected.add(to, selected.remove(from));
        notifyChange(to);
    }

    private void remove() {
        int row = ordered.getSelectedRow();
        if (!editable || row < 0 || row >= selected.size()) return;
        included.remove(selected.remove(row));
        notifyChange(Math.min(row, selected.size() - 1));
    }

    private void notifyChange(int row) {
        queue.fireTableDataChanged();
        available.repaint();
        controls();
        changed.run();
        if (row >= 0 && row < selected.size()) {
            ordered.setRowSelectionInterval(row, row);
            ordered.scrollRectToVisible(ordered.getCellRect(row, 0, true));
        }
    }

    private JTable table(Products model) {
        var table = new JTable(model);
        DeckersSwing.styleTable(table, PURPLE);
        table.setRowHeight(48);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setPreferredSize(new Dimension(1, 30));
        var header = new DefaultTableCellRenderer();
        header.setHorizontalAlignment(SwingConstants.CENTER);
        header.setOpaque(true);
        header.setForeground(text());
        header.setBackground(tableHeader(PURPLE));
        header.setFont(DeckersSwing.metaLabel("").getFont());
        table.getTableHeader().setDefaultRenderer(header);
        table.getTableHeader().setReorderingAllowed(false);
        table.setDefaultRenderer(String.class, new TextCell());
        var columns = table.getColumnModel();
        columns.getColumn(0).setMinWidth(42);
        columns.getColumn(0).setMaxWidth(46);
        columns.getColumn(1).setPreferredWidth(270);
        columns.getColumn(1).setCellRenderer(new ProductCell(model));
        columns.getColumn(2).setPreferredWidth(90);
        columns.getColumn(2).setMinWidth(72);
        columns.getColumn(3).setPreferredWidth(70);
        columns.getColumn(3).setMinWidth(62);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            int row = table.getSelectedRow();
            if (row < 0 || row >= model.rows.size()) return;
            var item = products.get(model.rows.get(row));
            if (item != null && DeckersTvPlayer.eligible(item)) preview.accept(DeckersTvSlide.ad(item));
        });
        return table;
    }

    private final class Products extends AbstractTableModel {
        private final boolean ordered;
        private List<Integer> rows = List.of();
        Products(boolean ordered) { this.ordered = ordered; }
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 4; }
        @Override public String getColumnName(int col) {
            return switch(col) {
                case 0 -> ordered ? "#" : "Ad";
                case 1 -> "Product";
                case 2 -> "Price";
                default -> "Stock";
            };
        }
        @Override public Class<?> getColumnClass(int col) { return col == 0 && !ordered ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int row, int col) { return col == 0 && !ordered && editable; }
        @Override public Object getValueAt(int row, int col) {
            int id = rows.get(row);
            var p = products.get(id);
            if (col == 0) return ordered ? Integer.toString(row + 1) : included.contains(id);
            if (col == 1) return p == null || p.name() == null ? "Unavailable product #" + id : DeckersTvSlide.title(p);
            if (col == 2) return p == null || p.price() == null ? "—" : CurrencyFormatter.format(p.price());
            return p != null && DeckersTvPlayer.eligible(p) ? Integer.toString(p.quantityOnHand()) : "Skipped";
        }

        @Override public void setValueAt(Object value, int row, int col) {
            if (!isCellEditable(row, col) || row < 0 || row >= rows.size()) return;
            int id = rows.get(row);
            if (Boolean.TRUE.equals(value)) {
                if (included.contains(id)) return;
                if (selected.size() >= LIMIT) {
                    message.accept("A playlist can hold up to " + LIMIT + " products.");
                    return;
                }
                included.add(id);
                selected.add(id);
            } else {
                included.remove(id);
                selected.remove(Integer.valueOf(id));
            }
            fireTableCellUpdated(row, col);
            notifyChange(-1);
            if (included.contains(id)) preview.accept(DeckersTvSlide.ad(products.get(id)));
        }
    }

    private static final class TextCell extends DefaultTableCellRenderer {
        TextCell() {
            setHorizontalAlignment(CENTER);
            putClientProperty("html.disable", true);
        }
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                boolean focused, int row, int col) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, col);
            setFont(table.getFont().deriveFont(col == 2 ? Font.BOLD : Font.PLAIN, 13f));
            setForeground(selected ? table.getSelectionForeground() : table.getForeground());
            setToolTipText(String.valueOf(value));
            if ("Skipped".equals(value)) setForeground(blend(text(), CORAL, .65));
            return this;
        }
    }

    private final class ProductCell extends JPanel implements javax.swing.table.TableCellRenderer {
        private final Products model;
        private final JLabel name = DeckersSwing.metaLabel("");
        private final JLabel sku = hint("");
        ProductCell(Products model) {
            super(new GridLayout(2, 1));
            this.model = model;
            setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 2));
            name.putClientProperty("html.disable", true);
            sku.setFont(sku.getFont().deriveFont(12f));
            add(name);
            add(sku);
        }
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                boolean focused, int row, int col) {
            var p = products.get(model.rows.get(row));
            setBackground(selected ? table.getSelectionBackground() : table.getBackground());
            name.setText(String.valueOf(value));
            setToolTipText(name.getText());
            sku.setText(p == null ? "Unavailable" : !DeckersTvPlayer.eligible(p) ? "Skipped until available"
                    : Objects.toString(p.sku(), "") + (p.brandName() == null || p.brandName().isBlank()
                    ? "" : "   ·   " + p.brandName()));
            setSize(table.getColumnModel().getColumn(col).getWidth(), table.getRowHeight(row));
            doLayout();
            return this;
        }
    }

    private final class Reorder extends TransferHandler {
        private int from = -1;
        @Override public int getSourceActions(JComponent c) { return editable ? MOVE : NONE; }
        @Override protected Transferable createTransferable(JComponent c) {
            from = ordered.getSelectedRow();
            return new StringSelection("");
        }
        @Override public boolean canImport(TransferSupport support) {
            return editable && support.isDrop() && support.getComponent() == ordered && from >= 0;
        }
        @Override public boolean importData(TransferSupport support) {
            if (!canImport(support)) return false;
            int to = ((JTable.DropLocation)support.getDropLocation()).getRow();
            reorder(from, to > from ? to-1 : to);
            return true;
        }
        @Override protected void exportDone(JComponent c, Transferable t, int action) { from = -1; }
    }
}
