package ui.screens.customorders;

import publishing.SublimationViewer;
import services.LanApiClient;
import ui.design.DeckersSwing;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import com.google.gson.JsonObject;
import publishing.Publication;
import java.util.List;
import java.util.Objects;

final class SublimationInventoryDialog extends JDialog {
    private final JLabel status = new JLabel("Loading sublimation items…");
    private final JButton preview = new JButton("Preview blank in 3D");
    private final JButton refresh = new JButton("Refresh");
    private final Rows rows = new Rows();
    private final JTable table = new JTable(rows);

    private record Row(LanApiClient.SublimationTemplate entry, boolean hasModel, boolean verified) {
        String state() {
            if (entry.width() == null || entry.height() == null || entry.width().signum() <= 0
                    || entry.height().signum() <= 0 || entry.unit() == null || entry.unit().isBlank())
                return "Needs printable dimensions";
            if (!hasModel) return "Needs 3D model";
            return verified ? "Verified" : "Draft · needs sample check";
        }
    }

    private SublimationInventoryDialog(Window owner) {
        super(owner, "Sublimation mockups", ModalityType.MODELESS);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(event -> updatePreview());
        add(new JScrollPane(table));
        var footer = DeckersSwing.panel();
        footer.setLayout(new BorderLayout(8, 4));
        var actions = DeckersSwing.panel();
        actions.add(refresh);
        actions.add(preview);
        footer.add(status, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);
        refresh.addActionListener(event -> load());
        preview.addActionListener(event -> showSelected());
        setSize(920, 550);
        setLocationRelativeTo(owner);
        updatePreview();
    }

    static void show(Window owner) {
        var dialog = new SublimationInventoryDialog(owner);
        dialog.setVisible(true);
        dialog.load();
    }

    private void load() {
        refresh.setEnabled(false);
        preview.setEnabled(false);
        status.setText("Loading model coverage…");
        UiTaskRunner.submit(this, "sublimation.inventory", () -> {
            var data = LanApiClient.publicationRequest("MODEL_INVENTORY", new JsonObject()).get("models");
            return List.of(Publication.JSON.fromJson(data, Row[].class));
        }, entries -> {
            rows.values = entries;
            rows.fireTableDataChanged();
            long verified = entries.stream().filter(Row::verified).count();
            status.setText(verified + " of " + entries.size() + " verified · Edit setups in Smart Studio");
            refresh.setEnabled(true);
            updatePreview();
        }, failure -> {
            status.setText(failure.getMessage());
            refresh.setEnabled(true);
        });
    }

    private Row selected() {
        int index = table.getSelectedRow();
        return index < 0 ? null : rows.values.get(table.convertRowIndexToModel(index));
    }

    private void updatePreview() {
        var selected = selected();
        preview.setEnabled(refresh.isEnabled() && selected != null && selected.hasModel);
    }

    private void showSelected() {
        var selected = selected();
        if (selected == null || !selected.hasModel) return;
        UiTaskRunner.submit(this, "sublimation.blank", () -> {
            var request = new JsonObject();
            request.addProperty("itemId", selected.entry.itemId());
            if (selected.entry.variantId() != null) request.addProperty("variantId", selected.entry.variantId());
            var result = LanApiClient.publicationRequest("MODEL_BLANK", request).get("setup");
            var setup = Publication.JSON.fromJson(result, LanApiClient.SublimationSetup.class);
            SublimationViewer.openBlank(selected.entry.product(), setup.model(), setup.surfaces(), setup.photos());
            return true;
        }, ignored -> {}, failure -> JOptionPane.showMessageDialog(this, failure.getMessage(),
                "3D product preview", JOptionPane.WARNING_MESSAGE));
    }

    private static final class Rows extends AbstractTableModel {
        private static final String[] COLUMNS = {"Product", "Variant / color", "Size", "Printable area", "Mockup status"};
        private List<Row> values = List.of();
        public int getRowCount() { return values.size(); }
        public int getColumnCount() { return COLUMNS.length; }
        public String getColumnName(int column) { return COLUMNS[column]; }
        public Object getValueAt(int rowIndex, int column) {
            var row = values.get(rowIndex);
            var entry = row.entry;
            return switch (column) {
                case 0 -> entry.product();
                case 1 -> (Objects.toString(entry.variant(), "") + " " + Objects.toString(entry.color(), "")).strip();
                case 2 -> Objects.toString(entry.productSize(), "");
                case 3 -> entry.width() == null || entry.height() == null ? ""
                        : entry.width().stripTrailingZeros().toPlainString() + " × "
                        + entry.height().stripTrailingZeros().toPlainString() + " " + Objects.toString(entry.unit(), "");
                default -> row.state();
            };
        }
    }
}
