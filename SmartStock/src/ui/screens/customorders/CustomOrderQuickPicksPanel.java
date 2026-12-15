package ui.screens.customorders;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import services.CustomOrderQuickPicks;
import services.LanCustomOrderCatalogAdminService;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.helpers.UiTaskRunner;

final class CustomOrderQuickPicksPanel extends JPanel {
    @FunctionalInterface
    interface Save {
        long run(String action, String field, Object value) throws Exception;
    }

    private final Save save;
    private final Runnable reload;
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Quick Pick","Inventory parts","Print presets","Status"},0) {
        @Override public boolean isCellEditable(int row,int column) { return false; }
    };
    private final JTable table = new JTable(model);
    private List<CustomOrderQuickPicks.Definition> definitions = List.of();
    private List<LanCustomOrderCatalogAdminService.Material> materials = List.of();
    private List<LanCustomOrderCatalogAdminService.Preset> presets = List.of();

    CustomOrderQuickPicksPanel(Save save, Runnable reload) {
        super(new BorderLayout(8,8));
        this.save = save;
        this.reload = reload;
        setBackground(DeckersPalette.surface());
        setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
        var actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.setOpaque(false);
        actions.add(button("New Quick Pick",() -> edit(null)));
        actions.add(button("Edit",() -> {
            var selected = selected();
            if (selected != null) edit(selected);
        }));
        actions.add(button("Deactivate",() -> {
            var selected = selected();
            if (selected == null || !selected.active()) return;
            if (JOptionPane.showConfirmDialog(this,"Deactivate " + selected.name() + "?",
                    "Deactivate Quick Pick",JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                mutate("DEACTIVATE_QUICK_PICK","quickPickId",selected.id(),this,reload);
            }
        }));
        DeckersSwing.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(26);
        add(actions,BorderLayout.NORTH);
        add(new JScrollPane(table),BorderLayout.CENTER);
    }

    void setState(LanCustomOrderCatalogAdminService.State state) {
        definitions = state.quickPicks() == null ? List.of() : state.quickPicks();
        materials = state.materials();
        presets = state.presets();
        model.setRowCount(0);
        for (var definition : definitions) {
            String parts = String.join(", ",definition.components().stream()
                    .map(p -> p.quantity() + " \u00d7 " + p.label()).toList());
            String prints = String.join(", ",definition.printPresetIds().stream().map(this::presetLabel).toList());
            model.addRow(new Object[]{definition.name(),parts,prints,definition.active()?"Active":"Inactive"});
        }
    }

    private CustomOrderQuickPicks.Definition selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : definitions.get(table.convertRowIndexToModel(row));
    }

    private String presetLabel(long id) {
        return presets.stream().filter(p -> p.presetId() == id).findFirst()
                .map(p -> materials.stream().filter(m -> m.materialId() == p.materialId()).findFirst()
                        .map(m -> m.name() + " / ").orElse("") + p.name())
                .orElse("Print preset #" + id);
    }

    private void edit(CustomOrderQuickPicks.Definition definition) {
        var dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
                definition == null ? "New Quick Pick" : "Edit Quick Pick",java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var name = new JTextField(definition == null ? "" : definition.name(),24);
        var active = new JCheckBox("Active",definition == null || definition.active());
        var top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("Name"));
        top.add(name);
        top.add(active);
        DeckersSwing.styleField(name);
        var parts = new ArrayList<CustomOrderQuickPicks.Component>();
        var prints = new ArrayList<Long>();
        if (definition != null) {
            parts.addAll(definition.components());
            prints.addAll(definition.printPresetIds());
        }
        var partModel = new DefaultListModel<String>();
        var printModel = new DefaultListModel<String>();
        var partList = new JList<>(partModel);
        var printList = new JList<>(printModel);
        partList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        printList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        Runnable render = () -> {
            partModel.clear();
            for (var part : parts) partModel.addElement(part.quantity() + " \u00d7 " + part.label());
            printModel.clear();
            for (var print : prints) printModel.addElement(presetLabel(print));
        };
        render.run();
        JButton addPart = button("Add inventory part",() -> CustomOrderInventorySearch.show(dialog,p -> {
            int quantity = quantity(dialog,1);
            if (quantity == 0) return;
            if (parts.stream().anyMatch(part -> part.productId() == p.productId())) {
                JOptionPane.showMessageDialog(dialog,"This item is already included. Use Change quantity.");
                return;
            }
            parts.add(new CustomOrderQuickPicks.Component(p.productId(),quantity,p.name(),p.sku()));
            render.run();
        },true));
        JButton changeQuantity = button("Change quantity",() -> {
            int row = partList.getSelectedIndex();
            if (row < 0) return;
            var part = parts.get(row);
            int quantity = quantity(dialog,part.quantity());
            if (quantity > 0) {
                parts.set(row,new CustomOrderQuickPicks.Component(part.productId(),quantity,part.name(),part.sku()));
                render.run();
            }
        });
        JButton addPrint = button("Add print preset",() -> {
            var available = presets.stream().filter(p -> p.active() && p.price() != null && "FIXED_PRESET".equals(p.pricingMode())
                            && !prints.contains(p.presetId())
                            && materials.stream().anyMatch(m -> m.active() && m.materialId() == p.materialId()))
                    .map(p -> new PrintChoice(p.presetId(),presetLabel(p.presetId()) + " ($" + p.price().stripTrailingZeros().toPlainString() + ")"))
                    .toArray(PrintChoice[]::new);
            if (available.length == 0) {
                JOptionPane.showMessageDialog(dialog,"No additional active fixed-price print presets are available.");
                return;
            }
            var chosen = (PrintChoice)JOptionPane.showInputDialog(dialog,"Select a print preset","Add print preset",
                    JOptionPane.PLAIN_MESSAGE,null,available,available[0]);
            if (chosen != null) {
                prints.add(chosen.id());
                render.run();
            }
        });
        var content = new JPanel(new GridLayout(1,2,8,0));
        content.add(listPanel("Inventory parts",partList,addPart,changeQuantity,
                button("Remove",() -> removeSelected(parts,partList,render))));
        content.add(listPanel("Print presets",printList,addPrint,button("Remove",() -> removeSelected(prints,printList,render))));
        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var saveButton = new JButton("Save Quick Pick");
        saveButton.addActionListener(e -> {
            if (name.getText().isBlank() || parts.isEmpty() || prints.isEmpty()) {
                JOptionPane.showMessageDialog(dialog,"Enter a name, at least one inventory part, and at least one print preset.");
                return;
            }
            saveButton.setEnabled(false);
            var request = new CustomOrderQuickPicks.Definition(definition == null ? null : definition.id(),
                    name.getText(),active.isSelected(),List.copyOf(parts),List.copyOf(prints));
            UiTaskRunner.submit(dialog,"custom-orders.save-quick-pick",() -> save.run("SAVE_QUICK_PICK","quickPick",request),
                    id -> { dialog.dispose(); reload.run(); },
                    failure -> { saveButton.setEnabled(true); showError(dialog,failure); });
        });
        bottom.add(saveButton);
        bottom.add(button("Cancel",dialog::dispose));
        dialog.add(top,BorderLayout.NORTH);
        dialog.add(content,BorderLayout.CENTER);
        dialog.add(bottom,BorderLayout.SOUTH);
        dialog.setSize(880,380);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void mutate(String action,String field,Object value,JComponent owner,Runnable success) {
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(owner),"custom-orders.update-quick-pick",() -> save.run(action,field,value),
                id -> success.run(),failure -> showError(owner,failure));
    }

    private static JPanel listPanel(String title,JList<String> list,JButton... buttons) {
        var panel = new JPanel(new BorderLayout(4,4));
        panel.setBorder(BorderFactory.createTitledBorder(title));
        panel.add(new JScrollPane(list),BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEFT,4,0));
        for (JButton button : buttons) actions.add(button);
        panel.add(actions,BorderLayout.SOUTH);
        return panel;
    }

    private static void removeSelected(List<?> entries,JList<String> list,Runnable render) {
        int index = list.getSelectedIndex();
        if (index >= 0) {
            entries.remove(index);
            render.run();
        }
    }

    private static int quantity(java.awt.Component owner,int initial) {
        Object result = JOptionPane.showInputDialog(owner,"Units required for one Quick Pick","Part quantity",
                JOptionPane.PLAIN_MESSAGE,null,null,Integer.toString(initial));
        if (result == null) return 0;
        try {
            int value = Integer.parseInt(result.toString().strip());
            if (value > 0) return value;
        } catch (NumberFormatException ignored) { }
        JOptionPane.showMessageDialog(owner,"Enter a positive whole quantity.");
        return 0;
    }

    private static JButton button(String text,Runnable action) {
        var button = new JButton(text);
        button.addActionListener(e -> action.run());
        return button;
    }

    private static void showError(java.awt.Component owner,Throwable failure) {
        JOptionPane.showMessageDialog(owner,failure.getMessage(),"Quick Picks",JOptionPane.ERROR_MESSAGE);
    }

    private record PrintChoice(long id,String label) {
        @Override public String toString() { return label; }
    }
}
