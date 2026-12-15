package ui.screens.customorders;

import services.CustomerSuppliedItem;
import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.OrderLineRequest;
import services.CustomOrderDataService.PrintAddonRequest;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import utils.CurrencyFormatter;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class CustomOrderCustomerItems {
    private CustomOrderCustomerItems() {}

    record Selection(UUID id, CustomerSuppliedItem item, int quantity) {
        String label() {
            return Stream.of(item.itemType(), item.color(), item.size(), item.brand())
                    .filter(value -> !value.isBlank()).collect(Collectors.joining(" / "));
        }
    }

    record Unit(CustomItemOption item, CustomOrderShirtText.Applied applied) {}

    static List<Selection> show(Component owner, List<Selection> initial) {
        var model = new DefaultTableModel(new String[]{"Item type *", "Color", "Size", "Brand", "Quantity", "ID"}, 0);
        for (var row : initial) {
            var item = row.item();
            model.addRow(new Object[]{item.itemType(), item.color(), item.size(), item.brand(), row.quantity(), row.id()});
        }
        if (initial.isEmpty()) addRow(model);
        JTable table = new JTable(model);
        table.removeColumn(table.getColumnModel().getColumn(5));
        table.setSurrendersFocusOnKeystroke(true);
        table.putClientProperty("terminateEditOnFocusLost", true);
        table.getAccessibleContext().setAccessibleName("Customer-supplied items and quantities");
        DeckersSwing.styleTable(table);
        var cellField = new JTextField();
        DeckersSwing.styleField(cellField);
        table.setDefaultEditor(Object.class, new DefaultCellEditor(cellField));
        table.getColumnModel().getColumn(0).setPreferredWidth(180);
        table.getColumnModel().getColumn(4).setPreferredWidth(65);
        table.changeSelection(0, 0, false, false);

        JButton add = new JButton("Add Item Row");
        JButton remove = new JButton("Remove Selected Rows");
        DeckersSwing.styleUtilityButton(add, DeckersPalette.ORANGE);
        DeckersSwing.styleUtilityButton(remove, DeckersPalette.ORANGE);
        add.addActionListener(event -> {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) return;
            addRow(model);
            int row = model.getRowCount() - 1;
            table.changeSelection(row, 0, false, false);
            table.requestFocusInWindow();
            if (table.editCellAt(row, 0)) table.getEditorComponent().requestFocusInWindow();
        });
        remove.addActionListener(event -> {
            if (table.isEditing()) table.getCellEditor().cancelCellEditing();
            int[] selected = table.getSelectedRows();
            for (int i = selected.length - 1; i >= 0; i--) model.removeRow(selected[i]);
            if (model.getRowCount() == 0) addRow(model);
        });

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actions.setOpaque(false);
        actions.add(add);
        actions.add(remove);
        var scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(570, 165));
        var panel = new JPanel(new BorderLayout(8, 8));
        panel.setBackground(DeckersPalette.surface());
        JLabel help = new JLabel("Enter each item and quantity. Print add-ons apply to every piece.");
        help.setForeground(DeckersPalette.text());
        panel.add(help, BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(actions, BorderLayout.SOUTH);
        while (JOptionPane.showOptionDialog(owner, panel, "Customer Items", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"Continue", "Cancel"}, "Continue") == 0) {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) continue;
            try {
                return selections(model);
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(owner, ex.getMessage(), "Customer Items", JOptionPane.ERROR_MESSAGE);
            }
        }
        return null;
    }

    private static void addRow(DefaultTableModel model) {
        model.addRow(new Object[]{"", "", "", "", 1, UUID.randomUUID()});
    }

    private static List<Selection> selections(DefaultTableModel model) {
        var result = new ArrayList<Selection>();
        for (int row = 0; row < model.getRowCount(); row++) {
            var type = model.getValueAt(row, 0).toString().trim();
            var color = model.getValueAt(row, 1).toString().trim();
            var size = model.getValueAt(row, 2).toString().trim();
            var brand = model.getValueAt(row, 3).toString().trim();
            var quantityText = model.getValueAt(row, 4).toString().trim();
            if (type.isEmpty() && color.isEmpty() && size.isEmpty() && brand.isEmpty() && quantityText.equals("1")) continue;
            if (type.isEmpty()) throw new IllegalArgumentException("Enter an item type on row " + (row + 1) + ".");
            int quantity;
            try {
                quantity = Integer.parseInt(quantityText);
                if (quantity < 1) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Enter a positive whole quantity on row " + (row + 1) + ".");
            }
            result.add(new Selection((UUID) model.getValueAt(row, 5), new CustomerSuppliedItem(type, color, size, brand), quantity));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Enter at least one customer item.");
        return List.copyOf(result);
    }

    static List<CustomOrderShirtText.Slot> slots(List<Selection> selection) {
        var slots = new ArrayList<CustomOrderShirtText.Slot>();
        for (var row : selection) {
            String label = row.label();
            for (int index = 0; index < row.quantity(); index++) {
                int piece = index + 1;
                slots.add(new CustomOrderShirtText.Slot(row.id() + ":" + piece, label, piece));
            }
        }
        return slots;
    }

    static BigDecimal discount(BigDecimal charge, BigDecimal percent) {
        return charge.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    static BigDecimal unitPrice(BigDecimal charge, BigDecimal percent) {
        return CurrencyFormatter.normalize(charge.subtract(discount(charge, percent)).max(BigDecimal.ZERO));
    }

    static List<Unit> expand(List<Selection> selection, List<PrintAddonRequest> addOns,
                             List<Map<String, String>> entries, String notes, BigDecimal percent,
                             String reason, String token, boolean pricePending) {
        if (!pricePending && addOns.isEmpty()) throw new IllegalArgumentException("Add at least one print add-on to the customer items.");
        if (addOns.stream().anyMatch(addOn -> addOn.printCharge().signum() < 0))
            throw new IllegalArgumentException("Enter a non-negative add-on charge.");
        BigDecimal zero = BigDecimal.ZERO;
        BigDecimal charge = CustomOrderInventoryBatch.addOnCharge(addOns);
        BigDecimal reduction = discount(charge, percent);
        BigDecimal unitPrice = unitPrice(charge, percent);
        int lineCount = addOns.stream().mapToInt(PrintAddonRequest::printLineCount).sum();
        var slots = slots(selection);
        CustomOrderShirtText.validate(slots, entries);
        var units = new ArrayList<Unit>();
        int slotIndex = 0;
        for (var row : selection) {
            var supplied = row.item();
            var item = new CustomItemOption(null, supplied.name(), supplied.size(), supplied.color(), null,
                    "SERVICE", "FIXED", zero, false, null, null, null, null, null);
            var request = new OrderLineRequest(null, null, supplied.name(), null, "FIXED", unitPrice,
                    supplied.details(), notes, null, null, null, null, null, zero, zero, null, null, null, null,
                    charge, lineCount, charge, percent, reduction, null, null, reason, zero, zero, null, null,
                    null, null, addOns, token, null, supplied.size(), supplied.color(), supplied);
            for (int index = 0; index < row.quantity(); index++) {
                units.add(new Unit(item, CustomOrderShirtText.apply(request, slots.get(slotIndex++), entries)));
            }
        }
        return units;
    }
}
