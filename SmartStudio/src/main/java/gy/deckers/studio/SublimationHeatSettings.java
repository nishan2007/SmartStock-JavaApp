package gy.deckers.studio;

import services.HeatingSettings;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.Component;
import java.awt.Dimension;

final class SublimationHeatSettings {
    private SublimationHeatSettings() {}

    static void show(Component owner, HeatingSettings[] presets) {
        JTable table = table(presets);
        if (table.getRowCount() == 0) {
            JOptionPane.showMessageDialog(owner, "No heat settings are saved for this template.",
                    "Heat settings", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        var scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(610, table.getRowHeight() * table.getRowCount() + 34));
        JOptionPane.showMessageDialog(owner, scroll, "Saved heat settings", JOptionPane.PLAIN_MESSAGE);
    }

    static JTable table(HeatingSettings[] presets) {
        var rows = new DefaultTableModel(new String[]{"Preset", "Machine", "Wrap", "Temperature", "Time", "Pressure"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        if (presets != null) for (int index = 0; index < presets.length; index++) {
            HeatingSettings preset = presets[index];
            if (preset == null || preset.isEmpty()) continue;
            Object pressure = preset.pressure() == HeatingSettings.Pressure.KG && preset.pressureKg() != null
                    ? preset.pressureKg().stripTrailingZeros().toPlainString() + " kg" : preset.pressure();
            rows.addRow(new Object[]{index + 1, preset.machine(), preset.wrap(),
                    preset.temperature().stripTrailingZeros().toPlainString() + " " + preset.temperatureUnit(),
                    preset.timeSeconds() + " s", pressure});
        }
        JTable table = new JTable(rows);
        DeckersSwing.styleTable(table);
        table.getColumnModel().getColumn(0).setPreferredWidth(50);
        table.getColumnModel().getColumn(1).setPreferredWidth(140);
        return table;
    }
}
