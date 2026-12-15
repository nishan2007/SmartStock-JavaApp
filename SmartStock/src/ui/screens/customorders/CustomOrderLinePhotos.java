package ui.screens.customorders;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import publishing.PublicationImport;
import ui.design.DeckersPalette;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import static ui.screens.customorders.CustomOrderDetailsPanel.text;

/** Photo attachments shown under the instructions for their order line. */
final class CustomOrderLinePhotos extends JPanel {
    private static final int PREVIEW_SIZE = 108;

    static void addTo(JPanel card, JsonObject order, JsonObject line, JsonArray files) {
        String orderId = text(order, "custom_order_id");
        String lineId = text(line, "custom_order_line_id");
        if (files == null || orderId.isBlank() || lineId.isBlank()) return;

        JPanel photos = new JPanel(new OrderDetailsWrapLayout()) {
            @Override public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        photos.setOpaque(false);
        photos.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (var entry : files) {
            JsonObject file = entry.getAsJsonObject();
            if (lineId.equals(text(file, "custom_order_line_id"))
                    && text(file, "content_type").startsWith("image/")) {
                photos.add(new CustomOrderLinePhotos(Long.parseLong(orderId), file));
            }
        }
        if (photos.getComponentCount() > 0) card.add(photos);
    }

    private CustomOrderLinePhotos(long orderId, JsonObject file) {
        super(new BorderLayout(0, 4));
        setOpaque(false);
        String name = text(file, "filename");
        UUID id = UUID.fromString(text(file, "file_id"));

        JLabel preview = new JLabel("Loading photo…", SwingConstants.CENTER);
        preview.setPreferredSize(new Dimension(150, PREVIEW_SIZE + 4));
        preview.setOpaque(true);
        preview.setBackground(DeckersPalette.background());
        preview.setForeground(DeckersPalette.text());
        preview.setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
        preview.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        preview.setToolTipText("Double-click to open " + name);
        preview.getAccessibleContext().setAccessibleName("Photo preview for " + name);
        preview.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2) {
                    UiTaskRunner.submit(SwingUtilities.getWindowAncestor(preview), "orders.open-photo." + id, () -> {
                        Desktop.getDesktop().open(CustomOrderMediaDialog.download(orderId, id, false, name).toFile());
                        return null;
                    }, ignored -> {}, failure -> JOptionPane.showMessageDialog(preview,
                            "Could not open photo: " + failure.getMessage()));
                }
            }
        });
        add(preview, BorderLayout.CENTER);

        JLabel filename = new JLabel(name);
        filename.putClientProperty("html.disable", true);
        filename.setForeground(DeckersPalette.text());
        filename.setPreferredSize(new Dimension(150, filename.getPreferredSize().height));
        JButton copy = new JButton("Copy photo");
        copy.setToolTipText("Copy original file " + name);
        copy.addActionListener(event -> CustomOrderAttachmentClipboard.copy(copy, orderId, List.of(file)));

        JPanel actions = new JPanel(new BorderLayout(0, 3));
        actions.setOpaque(false);
        actions.add(filename, BorderLayout.NORTH);
        actions.add(copy, BorderLayout.SOUTH);
        add(actions, BorderLayout.SOUTH);

        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0
                    && isShowing() && preview.getIcon() == null) {
                preview.setText("Loading photo…");
                UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this), "orders.photo-preview." + id,
                        () -> loadThumbnail(orderId, id, name), icon -> {
                            preview.setText(null);
                            preview.setIcon(icon);
                        }, failure -> preview.setText("Preview unavailable"));
            }
        });
    }

    private static ImageIcon loadThumbnail(long orderId, UUID id, String filename) throws Exception {
        var path = CustomOrderMediaDialog.download(orderId, id, false, filename);
        try {
            var image = PublicationImport.decodeImage(Files.newInputStream(path), PREVIEW_SIZE);
            if (image == null) throw new IOException("Photo could not be read.");
            return new ImageIcon(image);
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(path.getParent());
        }
    }
}
