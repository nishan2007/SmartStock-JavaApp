package ui.screens.customorders;

import services.CustomPrintType;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.table.TableCellEditor;
import java.awt.*;
import java.util.*;
import java.util.stream.Collectors;

/** Shared checklist for item details and the inventory grid. */
final class PrintTypePicker extends JButton {
    record Selection(Set<CustomPrintType> types) {
        Selection {
            var ordered = EnumSet.noneOf(CustomPrintType.class);
            ordered.addAll(types);
            types = Collections.unmodifiableSet(ordered);
        }
        @Override public String toString() {
            return types.isEmpty() ? "Unassigned" :
                    types.stream().map(Object::toString).collect(Collectors.joining(", "));
        }
    }

    private Selection selection = new Selection(Set.of());

    PrintTypePicker() {
        DeckersSwing.styleUtilityButton(this, DeckersPalette.ORANGE);
        setSelection(selection);
        addActionListener(e -> choose());
    }

    Selection selection() { return selection; }

    void setSelection(Selection value) {
        selection = value;
        setText(value.types().isEmpty() ? "Choose print types" :
                value.types().size() == 1 ? value.toString() : value.types().size() + " print types");
        setToolTipText(value.toString());
        getAccessibleContext().setAccessibleDescription(value.toString());
    }

    boolean choose() {
        var checks = new EnumMap<CustomPrintType,JCheckBox>(CustomPrintType.class);
        var choices = new JPanel(new GridLayout(0, 2, 12, 6));
        for (var type : CustomPrintType.values()) {
            var box = new JCheckBox(type.toString(), selection.types().contains(type));
            checks.put(type, box);
            choices.add(box);
        }
        Object[] content = {"Select all methods available for this item and its variants.", choices,
                "Website group and shirt designer settings stay unchanged."};
        if (JOptionPane.showConfirmDialog(this, content, "Print types",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return false;
        var result = EnumSet.noneOf(CustomPrintType.class);
        checks.forEach((type, box) -> { if (box.isSelected()) result.add(type); });
        setSelection(new Selection(result));
        return true;
    }

    static final class Cell extends AbstractCellEditor implements TableCellEditor {
        private final PrintTypePicker picker = new PrintTypePicker();
        @Override public Object getCellEditorValue() { return picker.selection(); }
        @Override public Component getTableCellEditorComponent(JTable table, Object value,
                                                               boolean selected, int row, int column) {
            picker.setSelection((Selection) value);
            SwingUtilities.invokeLater(() -> {
                if (table.getCellEditor() != this || table.getEditingRow() != row) return;
                if (picker.choose()) stopCellEditing();
                else cancelCellEditing();
            });
            return picker;
        }
    }
}
