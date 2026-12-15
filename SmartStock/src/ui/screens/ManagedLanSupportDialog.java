package ui.screens;

import managers.SessionManager;
import models.ManagedDevice;
import services.LanApiClient;
import services.LanSupportClient;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import java.awt.GridLayout;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

final class ManagedLanSupportDialog {
    private ManagedLanSupportDialog() {}

    static void open(JFrame owner, ManagedDevice device) {
        UiTaskRunner.submit(owner,"devices.lan-support", LanApiClient::loadLanSupportState,
                state -> show(owner,device,state), error -> showError(owner,error));
    }

    private static void show(JFrame owner, ManagedDevice device, LanSupportClient.State state) {
        if (state.lanSupport() == null) {
            LanSupportDialog.show(owner,device);
            return;
        }
        Map<String,LanSupportClient.Status> statuses = new HashMap<>();
        state.lanSupport().forEach(status -> statuses.put(status.deviceId(),status));
        var target = statuses.get(device.getDeviceId());
        JPanel fields = new JPanel(new GridLayout(0,1,0,6));
        fields.add(new JLabel(target == null ? "Windows enrollment pending"
                : target.online() ? "Windows helper online · " + target.address() : "Windows helper offline"));
        boolean current = device.getDeviceId().equals(SessionManager.getCurrentDeviceId());
        boolean eligible = target != null && device.isApproved() && !device.isBlocked();
        JComboBox<Choice> choices = new JComboBox<>();
        choices.addItem(new Choice(null,"None"));
        for (ManagedDevice candidate : state.devices()) {
            var operator = statuses.get(candidate.getDeviceId());
            if (eligible && operator != null && operator.operator()
                    && target.storeId() != null && Objects.equals(target.storeId(),operator.storeId())
                    && !candidate.getDeviceId().equals(device.getDeviceId()) && candidate.isApproved() && !candidate.isBlocked()) {
                Choice choice = new Choice(candidate.getDeviceId(),candidate.getDisplayName());
                choices.addItem(choice);
                if (choice.id().equals(target.maintenanceDeviceId())) choices.setSelectedItem(choice);
            }
        }
        JLabel label = new JLabel("Maintenance PC");
        label.setLabelFor(choices);
        fields.add(label);
        fields.add(choices);
        if (target != null && target.maintenanceDeviceId() != null && choices.getSelectedIndex() == 0) {
            fields.add(new JLabel("The assigned PC is currently ineligible."));
        }
        if (target != null && target.operator()) fields.add(new JLabel("This device has a registered maintenance key."));

        var options = new java.util.ArrayList<String>();
        if (eligible) options.add("Save Assignment");
        if (current && eligible) options.add("Register This PC");
        if (target != null && target.operator()) options.add("Remove Maintenance Key");
        options.add("Export Store Enrollment");
        options.add("Manual Setup");
        options.add("Close");
        int clicked = JOptionPane.showOptionDialog(owner,fields,"LAN Support — " + device.getDisplayName(),
                JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,options.toArray(),"Close");
        if (clicked < 0) return;
        switch (options.get(clicked)) {
            case "Save Assignment" -> {
                Choice selected = (Choice) choices.getSelectedItem();
                change(owner,device,() -> LanSupportClient.assign(device.getDeviceId(),selected.id()));
            }
            case "Register This PC" -> change(owner,device,LanSupportClient::registerOperator);
            case "Remove Maintenance Key" -> {
                if (JOptionPane.showConfirmDialog(owner,"Remove this maintenance key and clear its assignments?",
                        "LAN Support", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                    change(owner,device,() -> LanSupportClient.clearOperator(device.getDeviceId()));
                }
            }
            case "Export Store Enrollment" -> export(owner,device);
            case "Manual Setup" -> LanSupportDialog.show(owner,device);
        }
    }

    private static void export(JFrame owner, ManagedDevice device) {
        String address = JOptionPane.showInputDialog(owner,"Store server private IPv4 address");
        if (address == null) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("smartstock-lan-enrollment.json"));
        if (chooser.showSaveDialog(owner) == JFileChooser.APPROVE_OPTION) {
            change(owner,device,() -> LanSupportClient.exportTrust(chooser.getSelectedFile().toPath(),address.strip()));
        }
    }

    private static void change(JFrame owner, ManagedDevice device, Operation action) {
        UiTaskRunner.submit(owner,"devices.lan-support.change",() -> {
            action.run();
            return null;
        }, ignored -> open(owner,device), error -> showError(owner,error));
    }

    private static void showError(JFrame owner, Throwable error) {
        JOptionPane.showMessageDialog(owner,error.getMessage(),"LAN Support",JOptionPane.ERROR_MESSAGE);
    }

    private record Choice(String id,String name) {
        @Override public String toString() { return name; }
    }

    @FunctionalInterface
    private interface Operation { void run() throws Exception; }
}
