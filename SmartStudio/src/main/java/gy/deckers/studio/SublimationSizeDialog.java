package gy.deckers.studio;

import services.LanApiClient.SublimationTemplate;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

final class SublimationSizeDialog {
    private SublimationSizeDialog() {}

    static SublimationTemplate ask(Component parent, SublimationTemplate item, double bleed, boolean canEdit) {
        var size = SublimationSheet.finishedSize(item);
        if (!canEdit && size == null) {
            JOptionPane.showMessageDialog(parent, "A user with catalog permission must set the finished size for "
                    + item.product() + ".", "No shared template yet", JOptionPane.INFORMATION_MESSAGE);
            return null;
        }
        var width = new JTextField(9);
        var height = new JTextField(9);
        var unit = new JComboBox<>(new String[]{"IN", "CM", "MM"});
        if (size != null) {
            String original = item.unit().strip().toUpperCase(Locale.ROOT);
            boolean convert = !List.of("IN", "CM", "MM").contains(original);
            unit.setSelectedItem(convert ? "MM" : original);
            width.setText((convert ? size.width() : item.width()).stripTrailingZeros().toPlainString());
            height.setText((convert ? size.height() : item.height()).stripTrailingZeros().toPlainString());
        }
        width.setEditable(canEdit);
        height.setEditable(canEdit);
        unit.setEnabled(canEdit);
        var fields = DeckersSwing.panel();
        fields.setLayout(new GridLayout(0, 2, 8, 6));
        fields.add(new JLabel("Finished width"));
        fields.add(width);
        fields.add(new JLabel("Finished height"));
        fields.add(height);
        fields.add(new JLabel("Unit"));
        fields.add(unit);
        String target = item.product() + (item.variantId() == null ? "" :
                " · " + java.util.Objects.toString(item.variant(), "") + " #" + item.variantId());
        Object[] message = {target, "Enter the printable area without bleed.", fields,
                "Studio adds " + bleed + " mm of bleed per edge.",
                canEdit ? "Changes are saved to SmartStock immediately. Save the design separately."
                        : "You can use the current SmartStock size."};
        String[] options = {canEdit ? "Save size and continue" : "Use size", "Cancel"};
        while (JOptionPane.showOptionDialog(parent, message, "No shared template yet", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]) == 0) {
            try {
                if (!canEdit && SublimationSheet.from(item, bleed) != null) return item;
                return measured(item, width.getText(), height.getText(), (String)unit.getSelectedItem(), bleed);
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(parent, ex.getMessage(), "Check template size", JOptionPane.WARNING_MESSAGE);
                if (!canEdit) return null;
            }
        }
        return null;
    }

    static SublimationTemplate measured(SublimationTemplate item, String width, String height, String unit, double bleed) {
        var sized = new SublimationTemplate(item.itemId(), item.variantId(), item.product(), item.variant(), item.color(),
                dimension(width), dimension(height), unit, item.heatingPresets(), item.productSize());
        if (SublimationSheet.from(sized, bleed) == null)
            throw new IllegalArgumentException("Each side including bleed must fit within 5080 mm.");
        return sized;
    }

    private static BigDecimal dimension(String input) {
        String value = input.strip();
        if (value.matches("(?:[0-9]{1,5}(?:[.][0-9]{0,3})?|[.][0-9]{1,3})")) {
            var number = new BigDecimal(value);
            if (number.signum() > 0 && number.compareTo(BigDecimal.valueOf(10000)) <= 0) return number;
        }
        throw new IllegalArgumentException("Enter a positive width and height with up to three decimal places.");
    }
}
