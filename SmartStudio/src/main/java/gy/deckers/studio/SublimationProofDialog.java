package gy.deckers.studio;

import publishing.Publication;
import publishing.SublimationSurface;
import ui.design.DeckersSwing;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.Map;
import java.util.concurrent.ExecutionException;

final class SublimationProofDialog {
    static void show(Component owner, Publication document, int page, Map<String, String> fields) {
        var views = document.sublimationSurface.surface().views();
        var dialog = new JDialog(SwingUtilities.getWindowAncestor(owner),
                document.title + " — product proof", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var preview = new JLabel("", SwingConstants.CENTER);
        var flat = new JLabel("", SwingConstants.CENTER);
        var viewSelector = new JComboBox<>(views.stream().map(SublimationSurface.View::name).toArray(String[]::new));
        var note = new JLabel(" ");
        var save = new JButton("Save proof PNG…");
        var header = DeckersSwing.panel();
        var label = new JLabel("Product view");
        label.setLabelFor(viewSelector);
        header.add(label);
        header.add(viewSelector);
        header.add(save);
        if (publishing.SublimationViewer.hasModel(document)) {
            var rotate = new JButton("Open 3D preview");
            rotate.addActionListener(event -> publishing.SublimationViewer.openDesignAsync(dialog, document, page, fields));
            header.add(rotate);
        }
        dialog.add(header, BorderLayout.NORTH);
        var comparison = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                pane("Artwork and guides", flat), pane("Finished-product proof", preview));
        comparison.setResizeWeight(.45);
        dialog.add(comparison, BorderLayout.CENTER);
        dialog.add(note, BorderLayout.SOUTH);

        int[] revision = {0};
        BufferedImage[] result = {null};
        new SwingWorker<BufferedImage, Void>() {
            @Override protected BufferedImage doInBackground() {
                return SublimationProof.artwork(document, page, fields, 340, true);
            }
            @Override protected void done() {
                if (!dialog.isDisplayable()) return;
                try { flat.setIcon(new ImageIcon(get())); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                catch (ExecutionException ex) { flat.setText("Artwork preview unavailable"); }
            }
        }.execute();
        Runnable render = () -> {
            int request = ++revision[0];
            var view = views.get(viewSelector.getSelectedIndex());
            save.setEnabled(false);
            preview.setIcon(null);
            note.setText("Rendering product proof…");
            new SwingWorker<BufferedImage, Void>() {
                @Override protected BufferedImage doInBackground() throws Exception {
                    return SublimationProof.render(document, page, fields, view);
                }
                @Override protected void done() {
                    if (request != revision[0] || !dialog.isDisplayable()) return;
                    try {
                        result[0] = get();
                        preview.setIcon(new ImageIcon(SublimationSetupDialog.scale(result[0], 440)));
                        String placement = SublimationSheet.outsideSafeArea(document, page)
                                ? "Some text or codes cross the safe area." : "Finished-product placement preview";
                        note.setText(document.sublimationSurface.surface().verified() ? placement : "Calibration sample · " + placement);
                        save.setEnabled(true);
                    } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                    catch (ExecutionException ex) { note.setText(ex.getCause().getMessage()); }
                }
            }.execute();
        };
        viewSelector.addActionListener(e -> render.run());
        save.addActionListener(e -> {
            var chooser = new JFileChooser();
            chooser.setFileFilter(new FileNameExtensionFilter("PNG image", "png"));
            if (chooser.showSaveDialog(dialog) != JFileChooser.APPROVE_OPTION) return;
            var chosen = chooser.getSelectedFile().toPath();
            var path = chosen.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".png")
                    ? chosen : chosen.resolveSibling(chosen.getFileName() + ".png");
            if (Files.exists(path) && JOptionPane.showConfirmDialog(dialog, "Replace " + path.getFileName() + "?",
                    "Save proof", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            try {
                savePng(result[0], path);
                note.setText("Saved " + path.getFileName());
            } catch (java.io.IOException ex) { note.setText(ex.getMessage()); }
        });
        var screen = owner.getGraphicsConfiguration().getBounds();
        dialog.setSize(Math.min(1030, screen.width - 48), Math.min(650, screen.height - 80));
        dialog.setLocationRelativeTo(owner);
        SwingUtilities.invokeLater(render);
        dialog.setVisible(true);
    }

    private static void savePng(BufferedImage image, Path path) throws java.io.IOException {
        Path pending = Files.createTempFile(path.toAbsolutePath().getParent(), ".proof-", ".png");
        try {
            if (!ImageIO.write(image, "PNG", pending.toFile())) throw new java.io.IOException("PNG export is unavailable.");
            try {
                Files.move(pending, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(pending, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static JPanel pane(String heading, JLabel image) {
        JPanel panel = DeckersSwing.panel();
        panel.setLayout(new BorderLayout());
        panel.add(new JLabel(heading, SwingConstants.CENTER), BorderLayout.NORTH);
        panel.add(new JScrollPane(image), BorderLayout.CENTER);
        return panel;
    }

    private SublimationProofDialog() {}
}
