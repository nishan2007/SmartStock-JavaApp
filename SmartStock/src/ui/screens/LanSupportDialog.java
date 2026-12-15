package ui.screens;

import com.google.gson.Gson;
import models.ManagedDevice;

import javax.swing.*;
import java.awt.GridLayout;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

final class LanSupportDialog {
    private static final Gson JSON = new Gson();
    private static final Path DEVICES = Path.of(System.getProperty("user.home"), ".smartstock", "lan-support", "devices");
    private static final String OCTET = "(?:0|[1-9][0-9]?|1[0-9]{2}|2[0-4][0-9]|25[0-5])";
    private static final String ADDRESS = "(?:10\\." + OCTET + "|172\\.(?:1[6-9]|2[0-9]|3[01])|192\\.168)"
            + "\\." + OCTET + "\\." + OCTET;

    private LanSupportDialog() {}

    static void show(JFrame owner, ManagedDevice device) {
        try {
            UUID deviceId = UUID.fromString(device.getDeviceId());
            Path path = DEVICES.resolve(deviceId + ".json");
            Connection saved = Files.exists(path) ? JSON.fromJson(Files.readString(path), Connection.class) : null;
            JTextField target = new JTextField(saved == null ? "" : saved.deviceAddress(), 24);
            JTextField maintenance = new JTextField(saved == null ? "" : saved.maintenanceAddress(), 24);
            JTextField account = new JTextField(saved == null ? "" : saved.supportUser(), 24);
            JTextField hostKey = new JTextField(saved == null ? "" : saved.hostKey(), 24);
            JPanel fields = new JPanel(new GridLayout(0, 1, 0, 4));
            fields.add(new JLabel("Store: " + (device.getLastStoreName() == null ? "Unassigned" : device.getLastStoreName())));
            fields.add(new JLabel("Connection ID: " + deviceId));
            fields.add(new JLabel("SSH port: 22222"));
            addField(fields, "Device LAN IPv4 address", target);
            addField(fields, "Maintenance computer LAN IPv4 address", maintenance);
            addField(fields, "Windows support account", account);
            addField(fields, "Verified device host public key (Ed25519)", hostKey);
            fields.add(new JLabel("Saved for this Windows user. Windows setup controls device access."));
            boolean maySave = device.isApproved() && !device.isBlocked();
            if (!maySave) {
                for (JTextField field : new JTextField[]{target, maintenance, account, hostKey}) {
                    field.setEditable(false);
                }
            }
            String[] options = maySave ? new String[]{"Save", "Export Windows Setup", "Remove", "Cancel"}
                    : new String[]{"Remove", "Cancel"};
            while (true) {
                int optionIndex = JOptionPane.showOptionDialog(owner, fields, "LAN Support — " + device.getDisplayName(),
                        JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[options.length - 1]);
                if (optionIndex < 0 || options[optionIndex].equals("Cancel")) {
                    return;
                }
                if (options[optionIndex].equals("Remove")) {
                    Files.deleteIfExists(path);
                    return;
                }
                if (options[optionIndex].equals("Export Windows Setup")) {
                    exportSetup(owner);
                    continue;
                }
                String deviceAddress = target.getText().strip();
                String maintenanceAddress = maintenance.getText().strip();
                String supportUser = account.getText().strip();
                String key = hostKey.getText().strip();
                if (deviceAddress.matches(ADDRESS) && maintenanceAddress.matches(ADDRESS)
                        && !deviceAddress.equals(maintenanceAddress) && supportUser.matches("[a-zA-Z][a-zA-Z0-9._-]{0,19}")
                        && key.matches("ssh-ed25519 [A-Za-z0-9+/]{68}(?:[ \\t][^\\r\\n]*)?")) {
                    save(path, new Connection(device.getDisplayName(), device.getLastStoreName(), deviceAddress,
                            maintenanceAddress, supportUser, key.substring(0, 80)));
                    return;
                }
                JOptionPane.showMessageDialog(owner, "Enter two distinct private IPv4 addresses, a local Windows account,"
                        + " and the Ed25519 device host public key.", "Check connection details", JOptionPane.WARNING_MESSAGE);
            }
        } catch (IOException | RuntimeException failure) {
            JOptionPane.showMessageDialog(owner, "Could not read or save LAN support details.",
                    "LAN Support", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void addField(JPanel fields, String label, JTextField input) {
        JLabel caption = new JLabel(label);
        caption.setLabelFor(input);
        fields.add(caption);
        fields.add(input);
    }

    private static void exportSetup(JFrame owner) throws IOException {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File("install-lan-support.ps1"));
        if (chooser.showSaveDialog(owner) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path target = chooser.getSelectedFile().toPath();
        if (Files.exists(target)) {
            JOptionPane.showMessageDialog(owner, "Choose a new file for the Windows setup script.",
                    "LAN Support", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try (InputStream source = LanSupportDialog.class.getResourceAsStream("/server-network/install-lan-support.ps1")) {
            if (source == null) {
                throw new IOException("Missing LAN support setup script");
            }
            Files.copy(source, target);
        }
    }

    private static void save(Path path, Connection connection) throws IOException {
        Files.createDirectories(DEVICES);
        Path temporary = Files.createTempFile(DEVICES, "connection-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(connection));
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private record Connection(String deviceName, String storeName, String deviceAddress, String maintenanceAddress,
                              String supportUser, String hostKey) {}
}
