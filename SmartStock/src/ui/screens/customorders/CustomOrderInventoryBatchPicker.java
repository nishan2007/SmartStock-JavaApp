package ui.screens.customorders;
import ui.helpers.ScanChoice;

import services.LanApiClient;
import services.LanApiClient.CatalogProduct;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;

import static ui.screens.customorders.CustomOrderInventoryBatch.Selection;

final class CustomOrderInventoryBatchPicker {
    private final JDialog dialog;
    private final IntUnaryOperator alreadyInCart;
    private final JTextField query = new JTextField(25);
    private final JButton search = new JButton("Search");
    private final JButton add = new JButton("Select Item");
    private final JLabel status = new JLabel("Search inventory, services and non-inventory items by name, SKU or barcode.");
    private final InventoryTable results = new InventoryTable(false);
    private final InventoryTable selected = new InventoryTable(true);
    private final JTable resultsTable = table(results);
    private final JTable selectedTable = table(selected);
    private List<Selection> confirmed;

    static List<Selection> show(Window owner, List<Selection> initial, IntUnaryOperator alreadyInCart) {
        var picker = new CustomOrderInventoryBatchPicker(owner, initial, alreadyInCart);
        picker.dialog.setVisible(true);
        return picker.confirmed;
    }

    private CustomOrderInventoryBatchPicker(Window owner, List<Selection> initial, IntUnaryOperator alreadyInCart) {
        this.alreadyInCart = alreadyInCart;
        selected.rows.addAll(initial);
        dialog = new JDialog(owner, "Add from Inventory", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setBackground(DeckersPalette.surface());
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        JPanel searchBar = new JPanel(new BorderLayout(8, 0));
        searchBar.setOpaque(false);
        DeckersSwing.styleField(query);
        query.getAccessibleContext().setAccessibleName("Inventory name, SKU or barcode");
        searchBar.add(query, BorderLayout.CENTER);
        var searchActions = new JPanel(new GridLayout(1, 0, 6, 0));
        searchActions.setOpaque(false);
        searchActions.add(search);
        searchActions.add(add);
        searchBar.add(searchActions, BorderLayout.EAST);
        content.add(searchBar, BorderLayout.NORTH);

        JSplitPane tables = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                tableSection("Search Results", resultsTable), tableSection("Selected Items", selectedTable));
        tables.setResizeWeight(0.5);
        content.add(tables);

        JButton remove = new JButton("Remove Selected");
        JButton cancel = new JButton("Cancel");
        JButton useItems = new JButton("Use Selected Items");
        for (JButton button : List.of(search, add, remove, cancel, useItems))
            DeckersSwing.styleUtilityButton(button, DeckersPalette.ORANGE);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.setOpaque(false);
        actions.add(remove);
        actions.add(cancel);
        actions.add(useItems);
        status.setForeground(DeckersPalette.text());
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.add(status, BorderLayout.NORTH);
        footer.add(actions, BorderLayout.SOUTH);
        content.add(footer, BorderLayout.SOUTH);

        search.addActionListener(event -> search(false));
        query.addActionListener(event -> search(true));
        add.addActionListener(event -> selectResult());
        add.setEnabled(false);
        resultsTable.getSelectionModel().addListSelectionListener(event ->
                add.setEnabled(search.isEnabled() && resultsTable.getSelectedRow() >= 0));
        resultsTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && resultsTable.rowAtPoint(event.getPoint()) >= 0) selectResult();
            }
        });
        remove.addActionListener(event -> removeSelected());
        cancel.addActionListener(event -> dialog.dispose());
        useItems.addActionListener(event -> confirm());
        dialog.setContentPane(content);
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(),
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        Rectangle screen = owner.getGraphicsConfiguration().getBounds();
        dialog.setSize(Math.min(840, screen.width - 30), Math.min(600, screen.height - 80));
        dialog.setLocationRelativeTo(owner);
    }

    private static JTable table(InventoryTable model) {
        JTable table = new JTable(model);
        DeckersSwing.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(26);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setSurrendersFocusOnKeystroke(true);
        table.putClientProperty("terminateEditOnFocusLost", true);
        int[] widths = {205, 65, 85, 105, 95, 130, 75};
        for (int column = 0; column < model.getColumnCount(); column++)
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        return table;
    }

    private static JPanel tableSection(String title, JTable table) {
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setBackground(DeckersPalette.surface());
        JLabel label = new JLabel(title);
        label.setForeground(DeckersPalette.text());
        panel.add(label, BorderLayout.NORTH);
        panel.add(new JScrollPane(table));
        return panel;
    }

    record Results(List<CatalogProduct> products,boolean exact) {}

    static Results inventoryMatches(LanApiClient.CatalogIdentifierLookup lookup){
        var stock=lookup.products().stream().filter(CustomOrderInventoryBatch::supported).toList();
        return new Results(stock,"MATCH".equals(lookup.status())&&stock.size()==1);
    }

    private static Results lookup(String term)throws Exception{
        if(!services.BarcodeNormalizer.normalize(term).isBlank()){
            var matches=inventoryMatches(LanApiClient.lookupCatalogIdentifier(term));
            if(!matches.products().isEmpty())return matches;
        }
        return new Results(LanApiClient.searchCatalog(term).stream().filter(CustomOrderInventoryBatch::supported).toList(),false);
    }

    private void search(boolean enter) {
        if (!search.isEnabled() || !commitQuantity()) return;
        String term = query.getText().trim();
        if (term.isEmpty()) {
            status.setText("Enter a name, SKU or barcode.");
            return;
        }
        search.setEnabled(false);
        add.setEnabled(false);
        results.rows.clear();
        results.fireTableDataChanged();
        status.setText("Searching inventory…");
        query.selectAll();
        UiTaskRunner.submit(dialog, "custom-orders.inventory-batch-search",
                () -> lookup(term), matches -> {
                    var orders=CustomOrders.ownerOf(dialog);
                    if(orders!=null) matches=new Results(matches.products().stream()
                            .filter(p->orders.allowsProduct(p.productId())).toList(),matches.exact());
                    if(!term.equals(query.getText().trim())){
                        search.setEnabled(true);
                        status.setText("Press Enter to search the new code.");
                        return;
                    }
                    for (var product : matches.products()) {
                        if (product.productId() > 0) {
                            results.rows.add(new Selection(product, 1));
                            int index = selected.indexOf(product.productId());
                            if (index >= 0) selected.replaceProduct(index, product);
                        }
                    }
                    results.fireTableDataChanged();
                    search.setEnabled(true);
                    if (!results.rows.isEmpty()) resultsTable.setRowSelectionInterval(0, 0);
                    status.setText(results.rows.isEmpty() ? "No inventory items found."
                            : "Select items, then enter quantities in Selected Items.");
                    if(enter && !results.rows.isEmpty() && services.BarcodeNormalizer.reusedLabel(term)){
                        resultsTable.clearSelection();
                        var picked=ScanChoice.select(dialog,term,matches.products(),ScanChoice.Row::product);
                        if(picked!=null){
                            int index=matches.products().indexOf(picked);
                            resultsTable.setRowSelectionInterval(index,index);
                            selectResult(true);
                        }
                    } else if(enter&&matches.exact()&&!results.rows.isEmpty())selectResult(true);
                }, failure -> {
                    search.setEnabled(true);
                    status.setText("Search failed. " + failure.getMessage());
                });
    }

    private void selectResult() {
        selectResult(false);
    }

    private void selectResult(boolean scan) {
        if (!search.isEnabled() || !commitQuantity()) return;
        int row = resultsTable.getSelectedRow();
        if (row < 0) return;
        var product = results.rows.get(row).product();
        int index = selected.indexOf(product.productId());
        if (index < 0 || scan) {
            int quantity=index<0?1:selected.rows.get(index).quantity()+1;
            try {
                CustomOrderInventoryBatch.validate(List.of(new Selection(product, quantity)), alreadyInCart);
            } catch (IllegalArgumentException e) {
                status.setText(e.getMessage());
                return;
            }
            if(index<0){
                index = selected.rows.size();
                selected.rows.add(new Selection(product, quantity));
                selected.fireTableRowsInserted(index, index);
            }else selected.setValueAt(quantity,index,6);
        } else {
            selected.replaceProduct(index, product);
        }
        selectedTable.changeSelection(index, selected.getColumnCount() - 1, false, false);
        if(scan){
            query.setText("");
            query.requestFocusInWindow();
            status.setText(product.name()+" × "+selected.rows.get(index).quantity()+" selected. Scan another item.");
            return;
        }
        selectedTable.requestFocusInWindow();
        status.setText("Edit the quantity for " + product.name() + " or search for another item.");
    }

    private void removeSelected() {
        if (selectedTable.isEditing()) selectedTable.getCellEditor().cancelCellEditing();
        int index = selectedTable.getSelectedRow();
        if (index < 0) return;
        selected.rows.remove(index);
        selected.fireTableRowsDeleted(index, index);
    }

    private boolean commitQuantity() {
        if (!selectedTable.isEditing() || selectedTable.getCellEditor().stopCellEditing()) return true;
        status.setText("Enter a whole number in the quantity column.");
        return false;
    }

    private void confirm() {
        if (!commitQuantity()) return;
        try {
            CustomOrderInventoryBatch.validate(selected.rows, alreadyInCart);
            confirmed = List.copyOf(selected.rows);
            dialog.dispose();
        } catch (IllegalArgumentException e) {
            status.setText(e.getMessage());
        }
    }

    private final class InventoryTable extends AbstractTableModel {
        private final String[] columns = {"Item", "Size", "Colour", "SKU", "Selling Price", "Available / Type", "Quantity"};
        private final boolean editable;
        private final List<Selection> rows = new ArrayList<>();

        InventoryTable(boolean editable) { this.editable = editable; }
        int indexOf(int productId) {
            for (int index = 0; index < rows.size(); index++)
                if (rows.get(index).product().productId() == productId) return index;
            return -1;
        }
        void replaceProduct(int index, CatalogProduct product) {
            rows.set(index, new Selection(product, rows.get(index).quantity()));
            fireTableRowsUpdated(index, index);
        }
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return editable ? columns.length : columns.length - 1; }
        @Override public String getColumnName(int column) { return columns[column]; }
        @Override public Class<?> getColumnClass(int column) { return column == 6 ? Integer.class : Object.class; }
        @Override public boolean isCellEditable(int row, int column) { return editable && column == 6; }
        @Override public void setValueAt(Object value, int row, int column) {
            rows.set(row, new Selection(rows.get(row).product(), value instanceof Integer quantity ? quantity : 0));
            fireTableCellUpdated(row, column);
        }
        @Override public Object getValueAt(int row, int column) {
            var entry = rows.get(row);
            var product = entry.product();
            return switch (column) {
                case 0 -> CustomOrderInventoryBatch.displayName(product);
                case 1 -> product.size();
                case 2 -> product.color();
                case 3 -> product.sku();
                case 4 -> product.price();
                case 5 -> !CustomOrderInventoryBatch.tracksStock(product) ? CustomOrderInventoryBatch.typeLabel(product.productType())
                        : Math.max(0, product.quantityOnHand() - alreadyInCart.applyAsInt(product.productId()));
                case 6 -> entry.quantity();
                default -> throw new IndexOutOfBoundsException(column);
            };
        }
    }
}
