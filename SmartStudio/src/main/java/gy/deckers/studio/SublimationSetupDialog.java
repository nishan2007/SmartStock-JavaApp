package gy.deckers.studio;

import publishing.SublimationSurface;
import publishing.SublimationSurface.Kind;
import publishing.SublimationSurface.Point;
import publishing.SublimationSurface.View;
import services.LanApiClient.SublimationSetup;
import services.LanApiClient.SublimationTemplate;
import ui.design.DeckersSwing;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.*;
import java.util.stream.Collectors;

final class SublimationSetupDialog {
    private static final String RECTANGLE = "0,0 1,0 1,1 0,1";
    private static final String INSET = "0.05,0.05 0.95,0.05 0.95,0.95 0.05,0.95";

    static SublimationSetup edit(Component owner, SublimationTemplate template, SublimationSetup setup, SublimationSurface current) {
        var size = SublimationSheet.finishedSize(template);
        var id = new JTextField(current == null ? (setup.surfaces().isEmpty() ? "face" : "") : current.id(), 14);
        id.setEditable(current == null);
        var name = new JTextField(current == null ? (setup.surfaces().isEmpty() ? "Face" : "") : current.name(), 16);
        var kind = new JComboBox<>(Kind.values());
        if (current != null) kind.setSelectedItem(current.kind());
        var width = new JTextField(current != null ? Double.toString(current.widthMm()) : size == null ? "" : size.width().toPlainString(), 8);
        var height = new JTextField(current != null ? Double.toString(current.heightMm()) : size == null ? "" : size.height().toPlainString(), 8);
        var bleed = new JTextField(current != null ? Double.toString(current.bleedMm()) : "3", 8);
        var mirror = new JCheckBox("Mirror transfers by default", current == null || current.mirror());
        var confirmed = new JCheckBox("Measured blank, proof and pressed sample checked");
        var outline = new JTextField(current != null ? format(current.outline()) : RECTANGLE, 30);
        var safe = new JTextField(current != null ? format(current.safeArea()) : INSET, 30);
        var exclusions = new JTextArea(current != null ? current.exclusions().stream().map(SublimationSetupDialog::format)
                .collect(Collectors.joining("\n")) : "", 3, 30);
        var photos = new LinkedHashMap<>(setup.photos());
        var views = new DefaultListModel<View>();
        if (current != null) current.views().forEach(views::addElement);
        var viewList = new JList<>(views);
        viewList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        viewList.setVisibleRowCount(3);
        viewList.setCellRenderer((list, value, index, selected, focus) ->
                new DefaultListCellRenderer().getListCellRendererComponent(list, value.name(), index, selected, focus));
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT));
        buttons.add(StudioWorkspaceShell.button("Add view…", () -> {
            if (views.size() >= 4) return;
            View view = editView(owner, template, photos, null, (Kind)kind.getSelectedItem());
            if (view != null) views.addElement(view);
        }));
        buttons.add(StudioWorkspaceShell.button("Calibrate view…", () -> {
            int row = viewList.getSelectedIndex();
            if (row < 0) return;
            View view = editView(owner, template, photos, views.get(row), (Kind)kind.getSelectedItem());
            if (view != null) views.set(row, view);
        }));
        buttons.add(StudioWorkspaceShell.button("Remove view", () -> {
            int row = viewList.getSelectedIndex();
            if (row >= 0) views.remove(row);
        }));

        var form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.add(formRow("Surface ID (lowercase)", id));
        form.add(formRow("Surface name", name));
        form.add(formRow("Template shape", kind));
        form.add(formRow("Finished width and height (mm)", width, height));
        form.add(formRow("Bleed per edge (mm)", bleed, mirror));
        form.add(formRow("Outline (x,y pairs from 0 to 1)", outline));
        form.add(formRow("Safe area (x,y pairs)", safe));
        form.add(formRow("Exclusions (one polygon per line)", new JScrollPane(exclusions)));
        form.add(formRow("Product photos", new JScrollPane(viewList)));
        form.add(buttons);
        form.add(formRow("Ready for production", confirmed));
        var scroll = new JScrollPane(form);
        scroll.setPreferredSize(new Dimension(720, 580));
        while (JOptionPane.showConfirmDialog(owner, scroll, "Sublimation surface setup",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                var surface = new SublimationSurface(id.getText().strip(), name.getText().strip(), (Kind)kind.getSelectedItem(),
                        number(width), number(height), number(bleed), mirror.isSelected(), points(outline.getText()),
                        points(safe.getText()), exclusions.getText().lines().filter(s -> !s.isBlank())
                        .map(SublimationSetupDialog::points).toList(), Collections.list(views.elements()), confirmed.isSelected());
                surface.validate();
                var surfaces = new ArrayList<>(setup.surfaces());
                if (current == null) {
                    if (surfaces.stream().anyMatch(existing -> existing.id().equals(surface.id())))
                        throw new IllegalArgumentException("That surface identifier is already in use.");
                    surfaces.add(surface);
                } else surfaces.set(surfaces.indexOf(current), surface);
                photos.keySet().retainAll(surfaces.stream().flatMap(s -> s.views().stream())
                        .map(View::asset).collect(Collectors.toSet()));
                return new SublimationSetup(setup.revision(), surfaces, photos, setup.model() == null ? null : setup.model().draft());
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(owner, ex.getMessage(), "Check surface setup", JOptionPane.WARNING_MESSAGE);
            }
        }
        return null;
    }

    private static View editView(Component owner, SublimationTemplate template, Map<String, String> photos, View initial, Kind kind) {
        var name = new JTextField(initial == null ? "" : initial.name(), 14);
        var from = new JTextField(initial == null ? "0" : Double.toString(initial.from()), 5);
        var to = new JTextField(initial == null ? "1" : Double.toString(initial.to()), 5);
        boolean wrap = kind == Kind.WRAP || kind == Kind.TAPERED_WRAP;
        var top = new JTextField(initial == null ? (wrap ? "0,0 0.5,0 1,0" : "0,0 1,0") : format(initial.top()), 33);
        var bottom = new JTextField(initial == null ? (wrap ? "0,1 0.5,1 1,1" : "0,1 1,1") : format(initial.bottom()), 33);
        var mask = new JTextField(initial == null ? RECTANGLE : format(initial.mask()), 33);
        var targets = new JComboBox<>(new String[]{"Top points", "Bottom points", "Mask"});
        var preview = new JLabel("Choose a photo of the blank");
        preview.setHorizontalAlignment(SwingConstants.CENTER);
        String[] encoded = {initial == null ? null : photos.get(initial.asset())};
        var pick = StudioWorkspaceShell.button("Choose blank photo…", () -> {
            var chooser = new JFileChooser();
            if (chooser.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION) return;
            try {
                encoded[0] = encodePhoto(StudioImageFile.load(chooser.getSelectedFile().toPath()).image());
                showPhoto(preview, encoded[0]);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(owner, ex.getMessage(), "Could not load photo", JOptionPane.WARNING_MESSAGE);
            }
        });
        showPhoto(preview, encoded[0]);
        JTextField[] fields = {top, bottom, mask};
        preview.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                Icon icon = preview.getIcon();
                if (icon == null) return;
                double x = (event.getX() - (preview.getWidth() - icon.getIconWidth()) / 2.0) / icon.getIconWidth();
                double y = (event.getY() - (preview.getHeight() - icon.getIconHeight()) / 2.0) / icon.getIconHeight();
                if (x < 0 || x > 1 || y < 0 || y > 1) return;
                JTextField field = fields[targets.getSelectedIndex()];
                field.setText((field.getText() + String.format(Locale.ROOT, " %.4f,%.4f", x, y)).strip());
            }
        });
        var form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        var catalogPhoto = StudioWorkspaceShell.button("Use catalog photo…", () ->
                chooseCatalogPhoto(preview, template, result -> {
                    encoded[0] = result;
                    showPhoto(preview, result);
                }));
        form.add(formRow("View name", name, pick, catalogPhoto));
        form.add(formRow("Visible artwork interval", from, to));
        form.add(formRow(wrap ? "A seam view can span 0.8 to 1.2." : "Use 0 to 1 for the whole face."));
        form.add(formRow("Top calibration (left to right)", top));
        form.add(formRow("Bottom calibration (left to right)", bottom));
        form.add(formRow("Printable mask", mask));
        form.add(formRow("Click photo to add points to", targets, StudioWorkspaceShell.button("Clear points",
                () -> fields[targets.getSelectedIndex()].setText(""))));
        form.add(preview);
        while (JOptionPane.showConfirmDialog(owner, form, "Calibrate product photo", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                if (encoded[0] == null || name.getText().isBlank()) throw new IllegalArgumentException("Choose a photo and enter a view name.");
                var asset = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(encoded[0].getBytes(StandardCharsets.UTF_8)));
                View result = new View(name.getText().strip(), asset, number(from), number(to),
                        points(top.getText()), points(bottom.getText()), points(mask.getText()));
                photos.put(asset, encoded[0]);
                return result;
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(owner, ex.getMessage(), "Check product view", JOptionPane.WARNING_MESSAGE);
            }
        }
        return null;
    }

    private static void chooseCatalogPhoto(JLabel preview, SublimationTemplate template,
                                           java.util.function.Consumer<String> chosen) {
        var window = SwingUtilities.getWindowAncestor(preview);
        ui.helpers.UiTaskRunner.submit(window, "sublimation.catalog-photos", () -> {
            var item = services.LanApiClient.loadCustomCatalogAdmin().items().stream()
                    .filter(row -> row.itemId() == template.itemId()).findFirst()
                    .orElseThrow(() -> new java.io.IOException("The catalog item is unavailable."));
            var images = new LinkedHashMap<String, String>();
            if (template.variantId() != null) {
                var variant = item.variants().stream()
                        .filter(row -> row.variantId() == template.variantId()).findFirst()
                        .orElseThrow(() -> new java.io.IOException("The catalog variant is unavailable."));
                addImages(images, "Variant", variant.imageUrl(), variant.additionalImageUrls());
            }
            addImages(images, template.variantId() == null ? "Item" : "Parent", item.imageUrl(), item.additionalImageUrls());
            if (images.isEmpty()) throw new java.io.IOException("The catalog has no photos for this blank.");
            return images;
        }, images -> {
            String selection = (String) JOptionPane.showInputDialog(window, "Choose a photo of the unprinted blank",
                    "Catalog photos", JOptionPane.PLAIN_MESSAGE, null, images.keySet().toArray(), images.keySet().iterator().next());
            if (selection == null) return;
            ui.helpers.UiTaskRunner.submit(window, "sublimation.catalog-photo", () -> {
                var image = utils.ImageCacheManager.loadImage(images.get(selection));
                if (image == null) throw new java.io.IOException("The catalog photo could not be read.");
                return encodePhoto(image);
            }, chosen, failure -> photoError(window, failure));
        }, failure -> photoError(window, failure));
    }

    private static void addImages(Map<String, String> images, String label, String primary, List<String> extra) {
        if (primary != null && !primary.isBlank()) images.put(label + " main photo", primary);
        if (extra == null) return;
        for (int i = 0; i < extra.size(); i++) {
            String url = extra.get(i);
            if (url != null && !url.isBlank() && !images.containsValue(url))
                images.put(label + " photo " + (i + 2), url);
        }
    }

    private static void photoError(Component owner, Throwable failure) {
        JOptionPane.showMessageDialog(owner, failure.getMessage(), "Could not load catalog photo", JOptionPane.WARNING_MESSAGE);
    }

    static void showPhoto(JLabel label, String encoded) {
        showPhoto(label, encoded, null);
    }

    static void showPhoto(JLabel label, String encoded, View view) {
        if (encoded == null) { label.setIcon(null); return; }
        try {
            var photo = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(encoded)));
            var preview = scale(photo, 350);
            if (view != null) {
                var outline = java.awt.geom.AffineTransform.getScaleInstance(preview.getWidth(), preview.getHeight())
                        .createTransformedShape(SublimationSurface.path(view.mask()));
                var g = preview.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(new Color(0x920D1A));
                    g.setStroke(new BasicStroke(3));
                    g.draw(outline);
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1, new float[]{4, 5}, 0));
                    g.draw(outline);
                } finally { g.dispose(); }
            }
            label.setIcon(new ImageIcon(preview));
            label.setText("");
        } catch (Exception ex) { label.setText("Photo unavailable"); label.setIcon(null); }
    }

    private static String encodePhoto(BufferedImage original) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(scale(original, 1000), "JPEG", bytes);
        String result = Base64.getEncoder().encodeToString(bytes.toByteArray());
        if (result.length() > 600_000) throw new IllegalArgumentException("Choose a smaller product photo.");
        return result;
    }

    static BufferedImage scale(BufferedImage image, int edge) {
        double ratio = Math.min(1, (double)edge / Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int)Math.round(ratio * image.getWidth()));
        int height = Math.max(1, (int)Math.round(ratio * image.getHeight()));
        var copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = copy.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally { graphics.dispose(); }
        return copy;
    }

    private static JPanel formRow(String name, Component... fields) {
        JPanel row = DeckersSwing.panel();
        row.setLayout(new FlowLayout(FlowLayout.LEFT, 8, 2));
        JLabel label = new JLabel(name);
        if (fields.length > 0) label.setLabelFor(fields[0]);
        row.add(label);
        for (Component field : fields) row.add(field);
        return row;
    }

    private static double number(JTextField field) {
        return Double.parseDouble(field.getText().strip());
    }

    private static List<Point> points(String input) {
        try {
            return Arrays.stream(input.strip().split("\\s+")).map(pair -> {
                String[] values = pair.split(",", -1);
                if (values.length != 2) throw new IllegalArgumentException();
                return new Point(Double.parseDouble(values[0]), Double.parseDouble(values[1]));
            }).toList();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Enter coordinates as space-separated x,y pairs.", ex);
        }
    }

    private static String format(List<Point> points) {
        return points.stream().map(p -> p.x() + "," + p.y()).collect(Collectors.joining(" "));
    }

    private SublimationSetupDialog() {}
}
