package gy.deckers.studio;

import ui.design.DeckersPalette;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Area;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.text.ParseException;
import java.util.function.Consumer;

final class PictureCropDialog {
    static PictureCrop choose(Component owner, BufferedImage image, PictureCrop initial) {
        var content = DeckersSwing.panel();
        content.setLayout(new BorderLayout(0, 8));
        var hint = new JLabel("Drag over the image to choose the area to keep.");
        content.add(hint, BorderLayout.NORTH);
        var fields = DeckersSwing.panel();
        fields.setLayout(new FlowLayout(FlowLayout.LEFT, 7, 2));
        var left = margin(fields, "Left %");
        var top = margin(fields, "Top %");
        var right = margin(fields, "Right %");
        var bottom = margin(fields, "Bottom %");
        var spinners = new JSpinner[]{left, top, right, bottom};
        Consumer<PictureCrop> show = crop -> {
            left.setValue(crop.x() * 100);
            top.setValue(crop.y() * 100);
            right.setValue(Math.max(0, (1 - crop.x() - crop.width()) * 100));
            bottom.setValue(Math.max(0, (1 - crop.y() - crop.height()) * 100));
        };
        var preview = new CropPreview(image, show);
        show.accept(initial);
        for (var spinner : spinners) spinner.addChangeListener(event -> preview.update(read(spinners)));
        preview.update(initial);
        content.add(preview, BorderLayout.CENTER);
        fields.add(StudioWorkspaceShell.button("Reset crop", () -> show.accept(PictureCrop.FULL)));
        content.add(fields, BorderLayout.SOUTH);
        while (JOptionPane.showConfirmDialog(owner, content, "Crop picture", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                for (var spinner : spinners) spinner.commitEdit();
                var crop = read(spinners);
                if (crop.valid()) return crop;
            } catch (ParseException ignored) {}
            JOptionPane.showMessageDialog(owner, "The crop must leave a visible area inside the image.",
                    "Crop picture", JOptionPane.WARNING_MESSAGE);
        }
        return null;
    }

    private static JSpinner margin(JPanel row, String name) {
        var field = new JSpinner(new SpinnerNumberModel(0., 0., 100., 1.));
        field.setEditor(new JSpinner.NumberEditor(field, "0.##"));
        var label = new JLabel(name);
        label.setLabelFor(field);
        row.add(label);
        row.add(field);
        return field;
    }

    private static PictureCrop read(JSpinner[] fields) {
        double left = percent(fields[0]), top = percent(fields[1]);
        return new PictureCrop(left, top, 1 - left - percent(fields[2]), 1 - top - percent(fields[3]));
    }

    private static double percent(JSpinner field) {
        return ((Number)field.getValue()).doubleValue() / 100;
    }

    private static final class CropPreview extends JPanel {
        private final BufferedImage source;
        private PictureCrop crop = PictureCrop.FULL;
        private Point2D anchor;

        CropPreview(BufferedImage source, Consumer<PictureCrop> changed) {
            this.source = source;
            setBackground(DeckersPalette.background());
            setPreferredSize(new Dimension(540, 365));
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
            getAccessibleContext().setAccessibleName("Crop preview. Use the percentage fields to edit with the keyboard.");
            var drag = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    if (SwingUtilities.isLeftMouseButton(event) && imageBounds().contains(event.getPoint()))
                        anchor = sourcePoint(event.getPoint());
                }

                @Override public void mouseDragged(MouseEvent event) {
                    if (anchor == null) return;
                    var end = sourcePoint(event.getPoint());
                    double width = Math.abs(end.getX() - anchor.getX());
                    double height = Math.abs(end.getY() - anchor.getY());
                    if (width < .0001 || height < .0001) return;
                    changed.accept(new PictureCrop(Math.min(end.getX(), anchor.getX()),
                            Math.min(end.getY(), anchor.getY()), width, height));
                }

                @Override public void mouseReleased(MouseEvent event) { anchor = null; }
            };
            addMouseListener(drag);
            addMouseMotionListener(drag);
        }

        void update(PictureCrop value) {
            if (value.valid()) {
                crop = value;
                repaint();
            }
        }

        private Rectangle2D imageBounds() {
            double scale = Math.max(.001, Math.min((getWidth() - 20.) / source.getWidth(),
                    (getHeight() - 20.) / source.getHeight()));
            double width = source.getWidth() * scale, height = source.getHeight() * scale;
            return new Rectangle2D.Double((getWidth() - width) / 2, (getHeight() - height) / 2, width, height);
        }

        private Point2D sourcePoint(Point point) {
            var b = imageBounds();
            return new Point2D.Double(unit((point.x - b.getX()) / b.getWidth()),
                    unit((point.y - b.getY()) / b.getHeight()));
        }

        private static double unit(double value) { return Math.max(0, Math.min(1, value)); }

        @Override protected void paintComponent(Graphics original) {
            super.paintComponent(original);
            var b = imageBounds();
            var g = (Graphics2D)original.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                var at = java.awt.geom.AffineTransform.getTranslateInstance(b.getX(), b.getY());
                at.scale(b.getWidth() / source.getWidth(), b.getHeight() / source.getHeight());
                g.drawImage(source, at, null);
                var selected = new Rectangle2D.Double(b.getX() + crop.x() * b.getWidth(),
                        b.getY() + crop.y() * b.getHeight(), crop.width() * b.getWidth(), crop.height() * b.getHeight());
                var shade = new Area(b);
                shade.subtract(new Area(selected));
                g.setColor(new Color(0, 0, 0, 126));
                g.fill(shade);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(3));
                g.draw(selected);
                g.setColor(DeckersPalette.PURPLE);
                g.setStroke(new BasicStroke(1));
                g.draw(selected);
            } finally { g.dispose(); }
        }
    }

    private PictureCropDialog() {}
}
