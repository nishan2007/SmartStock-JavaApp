package gy.deckers.studio;

import publishing.Publication;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;

final class TiledPosterDialog {
    record Selection(TiledPosters.Sheet sheet, TiledPosters.Options options, TiledPosters.Layout estimate,
                     boolean pdf) {}

    static Selection edit(Component owner, Publication design, int currentPage) {
        List<Integer> printable = TiledPosters.printablePages(design);
        if (printable.isEmpty()) throw new IllegalArgumentException("The design has no printable pages.");
        boolean currentPrintable = printable.contains(currentPage);
        JComboBox<String> pages = currentPrintable
                ? new JComboBox<>(new String[]{"Current page (" + (currentPage + 1) + ")", "All printable pages"})
                : new JComboBox<>(new String[]{"All printable pages"});
        var stock = new JComboBox<>(TiledPosters.Stock.values());
        var orientation = new JComboBox<>(new String[]{"Portrait", "Landscape"});
        var units = new JComboBox<>(new String[]{"Inches", "Millimetres"});
        var shortEdge = new JTextField("8.5", 7);
        var longEdge = new JTextField("11", 7);
        var assembly = new JComboBox<>(new String[]{"Overlap", "Edge-to-edge sections"});
        var overlap = new JTextField("0.25", 7);
        var margin = new JTextField("0.25", 7);
        var marks = new JCheckBox("Trim marks", true);
        var labels = new JCheckBox("Sheet labels", design.sublimationBleed == null);
        JPanel form = new JPanel(new GridBagLayout());
        field(form, 0, "Design pages", pages);
        field(form, 1, "Paper", stock);
        field(form, 2, "Orientation", orientation);
        field(form, 3, "Custom units", units);
        field(form, 4, "Short edge", shortEdge);
        field(form, 5, "Long edge", longEdge);
        field(form, 6, "Assembly", assembly);
        field(form, 7, "Overlap (in)", overlap);
        field(form, 8, "PDF margin (in)", margin);
        field(form, 9, "Guides", marks);
        field(form, 10, "", labels);

        Preview preview = new Preview(design);
        JLabel feedback = new JLabel(" ");
        JButton print = new JButton("Printer setup…");
        JButton pdf = new JButton("Save tiled PDF…");
        JButton cancel = new JButton("Cancel");
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        actions.add(cancel);
        actions.add(pdf);
        actions.add(print);
        JPanel content = new JPanel(new BorderLayout(14, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        content.add(new JLabel(finishedSize(design)), BorderLayout.NORTH);
        content.add(form, BorderLayout.WEST);
        content.add(preview, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout(0, 4));
        footer.add(feedback, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.SOUTH);
        content.add(footer, BorderLayout.SOUTH);

        JDialog dialog = dialog(owner, "Divide and Print", content);
        Selection[] selected = new Selection[1], result = new Selection[1];
        Runnable refresh = () -> {
            var paper = (TiledPosters.Stock) stock.getSelectedItem();
            boolean custom = paper == TiledPosters.Stock.CUSTOM;
            boolean overlaps = assembly.getSelectedIndex() == 0;
            units.setEnabled(custom);
            shortEdge.setEnabled(custom);
            longEdge.setEnabled(custom);
            overlap.setEnabled(overlaps);
            try {
                double customScale = units.getSelectedIndex() == 0 ? 72 : PublicationPrinting.POINTS_PER_MM;
                var sheet = new TiledPosters.Sheet(paper,
                        custom ? value(shortEdge, "short edge") * customScale : paper.shortInches * 72,
                        custom ? value(longEdge, "long edge") * customScale : paper.longInches * 72,
                        orientation.getSelectedIndex() == 1);
                var options = new TiledPosters.Options(currentPrintable && pages.getSelectedIndex() == 0
                        ? List.of(currentPage) : printable, overlaps ? value(overlap, "overlap") * 72 : 0,
                        marks.isSelected(), labels.isSelected());
                var layout = new TiledPosters.Layout(design, options, sheet.format(value(margin, "PDF margin") * 72));
                selected[0] = new Selection(sheet, options, layout, false);
                feedback.setText("Printer setup will update the preview with the printer’s margins.");
                preview.setLayoutPlan(layout);
            } catch (IllegalArgumentException ex) {
                selected[0] = null;
                feedback.setText(ex.getMessage());
                preview.setLayoutPlan(null);
            }
            print.setEnabled(selected[0] != null);
            pdf.setEnabled(selected[0] != null);
        };
        for (var combo : List.of(stock, orientation, assembly, pages))
            combo.addActionListener(e -> refresh.run());
        units.addActionListener(e -> {
            double conversion = units.getSelectedIndex() == 1 ? 25.4 : 1 / 25.4;
            convertEdge(shortEdge, conversion);
            convertEdge(longEdge, conversion);
            refresh.run();
        });
        for (var check : List.of(marks, labels)) check.addActionListener(e -> refresh.run());
        for (var field : List.of(shortEdge, longEdge, overlap, margin)) watch(field, refresh);
        cancel.addActionListener(e -> dialog.dispose());
        print.addActionListener(e -> {
            result[0] = selected[0];
            dialog.dispose();
        });
        pdf.addActionListener(e -> {
            var choice = selected[0];
            result[0] = new Selection(choice.sheet, choice.options, choice.estimate, true);
            dialog.dispose();
        });
        refresh.run();
        dialog.setVisible(true);
        preview.stop();
        return result[0];
    }

    static boolean confirmPrint(Component owner, Publication design, TiledPosters.Layout layout, String printer) {
        Preview preview = new Preview(design);
        preview.setLayoutPlan(layout);
        JPanel content = new JPanel(new BorderLayout(0, 7));
        content.add(new JLabel(finishedSize(design) + " · " + printer), BorderLayout.NORTH);
        content.add(preview, BorderLayout.CENTER);
        content.add(new JLabel("All sheets will print single-sided at actual size (100%)."), BorderLayout.SOUTH);
        StudioVisuals.styleTree(content);
        try {
            return JOptionPane.showOptionDialog(owner, content, "Confirm tiled print",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE, null,
                    new Object[]{"Print all " + layout.count + " sheets", "Cancel"}, "Cancel") == 0;
        } finally {
            preview.stop();
        }
    }

    private static String finishedSize(Publication design) {
        if (design.sublimationBleed != null)
            return "Transfer including bleed " + PrintCheck.size(design.width, design.height)
                    + (design.mirrorTransfer ? " · Mirrored" : " · Right-reading")
                    + " · " + Math.max(1, design.print.quantity) + " per design";
        return String.format(Locale.ROOT, "Finished artwork %.2f × %.2f in (%s)",
                design.width / 25.4, design.height / 25.4, PrintCheck.size(design.width, design.height));
    }

    private static void field(JPanel form, int row, String label, JComponent value) {
        var text = new JLabel(label);
        text.setLabelFor(value);
        var constraints = new GridBagConstraints();
        constraints.gridy = row;
        constraints.anchor = GridBagConstraints.LINE_START;
        constraints.insets = new Insets(3, 0, 3, 8);
        form.add(text, constraints);
        constraints.gridx = 1;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        form.add(value, constraints);
    }

    private static double value(JTextField field, String name) {
        try {
            double result = Double.parseDouble(field.getText().strip());
            if (Double.isFinite(result)) return result;
        } catch (NumberFormatException ignored) {
            // Editing an incomplete numeric value refreshes the validation message.
        }
        throw new IllegalArgumentException("Enter a valid " + name + ".");
    }

    private static void convertEdge(JTextField field, double conversion) {
        try {
            double edge = value(field, "paper edge") * conversion;
            if (Double.isFinite(edge)) field.setText(java.math.BigDecimal.valueOf(edge)
                    .setScale(8, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
        } catch (IllegalArgumentException ignored) {
            // Preserve invalid text so it can be corrected in the selected unit.
        }
    }

    private static void watch(JTextField field, Runnable action) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { action.run(); }
            @Override public void removeUpdate(DocumentEvent event) { action.run(); }
            @Override public void changedUpdate(DocumentEvent event) { action.run(); }
        });
    }

    private static JDialog dialog(Component owner, String title, JPanel content) {
        var dialog = new JDialog(SwingUtilities.getWindowAncestor(owner), title, Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(content);
        StudioVisuals.styleTree(content);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke("ESCAPE"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        return dialog;
    }

    private static final class Preview extends JPanel {
        private final JLabel summary = new JLabel(" ");
        private final JLabel sheetLabel = new JLabel(" ");
        private final SpinnerNumberModel sheetNumbers = new SpinnerNumberModel(1, 1, 1, 1);
        private final JSpinner sheet = new JSpinner(sheetNumbers);
        private final TiledPosters.Painter painter;
        private final Canvas canvas = new Canvas();
        private final Timer throttle = new Timer(130, e -> render());
        private TiledPosters.Layout layout;
        private BufferedImage image;
        private SwingWorker<BufferedImage, Void> worker;
        private long revision;
        private boolean stopped;
        private boolean changingSheet;

        Preview(Publication design) {
            super(new BorderLayout(0, 5));
            painter = new TiledPosters.Painter(design, 1024);
            throttle.setRepeats(false);
            add(summary, BorderLayout.NORTH);
            add(canvas, BorderLayout.CENTER);
            JPanel navigation = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
            JLabel sheetName = new JLabel("Sheet");
            sheetName.setLabelFor(sheet);
            navigation.add(sheetName);
            navigation.add(sheet);
            navigation.add(sheetLabel);
            add(navigation, BorderLayout.SOUTH);
            sheet.addChangeListener(e -> {
                if (!changingSheet) requestImage();
            });
        }

        void setLayoutPlan(TiledPosters.Layout value) {
            layout = value;
            int count = value == null ? 1 : value.count;
            changingSheet = true;
            sheetNumbers.setValue(Math.min(sheetNumbers.getNumber().intValue(), count));
            sheetNumbers.setMaximum(count);
            changingSheet = false;
            sheet.setEnabled(value != null);
            summary.setText(value == null ? " " : value.columns + " columns × " + value.rows
                    + " rows per design page · " + count + (count == 1 ? " sheet" : " sheets"));
            requestImage();
        }

        private void requestImage() {
            revision++;
            image = null;
            sheetLabel.setText(layout == null ? " " : layout.sheetLabel((int) sheet.getValue() - 1));
            canvas.repaint();
            if (layout != null) throttle.restart();
        }

        private void render() {
            if (stopped || layout == null || worker != null) return;
            var plan = layout;
            int index = (int) sheet.getValue() - 1;
            long version = revision;
            worker = new SwingWorker<>() {
                @Override protected BufferedImage doInBackground() {
                    var format = plan.format();
                    double zoom = Math.min(295 / format.getWidth(), 207 / format.getHeight());
                    int width = Math.max(1, (int) Math.ceil(format.getWidth() * zoom));
                    int height = Math.max(1, (int) Math.ceil(format.getHeight() * zoom));
                    var thumbnail = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                    Graphics2D graphics = thumbnail.createGraphics();
                    try {
                        graphics.setColor(Color.WHITE);
                        graphics.fillRect(0, 0, width, height);
                        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        graphics.scale(zoom, zoom);
                        painter.paint(graphics, plan, index);
                    } finally {
                        graphics.dispose();
                    }
                    return thumbnail;
                }

                @Override protected void done() {
                    worker = null;
                    if (stopped) return;
                    if (version != revision) {
                        render();
                        return;
                    }
                    try {
                        image = get();
                    } catch (Exception ex) {
                        sheetLabel.setText("Artwork preview unavailable");
                    }
                    canvas.repaint();
                }
            };
            worker.execute();
        }

        void stop() {
            stopped = true;
            throttle.stop();
            if (worker != null) worker.cancel(true);
        }

        private final class Canvas extends JComponent {
            @Override public Dimension getPreferredSize() { return new Dimension(320, 315); }

            @Override protected void paintComponent(Graphics original) {
                Graphics2D graphics = (Graphics2D) original.create();
                try {
                    graphics.setColor(StudioVisuals.BACKGROUND);
                    graphics.fillRect(0, 0, getWidth(), getHeight());
                    if (layout == null) return;
                    int overview = 100;
                    double zoom = Math.min((getWidth() - 24) / layout.width, (overview - 16) / layout.height);
                    double left = (getWidth() - layout.width * zoom) / 2;
                    double top = (overview - layout.height * zoom) / 2;
                    var selected = layout.tile((int) sheet.getValue() - 1);
                    for (int row = 0; row < layout.rows; row++) {
                        for (int col = 0; col < layout.columns; col++) {
                            var tile = layout.tile(row * layout.columns + col);
                            var cell = new Rectangle2D.Double(left + tile.x() * zoom, top + tile.y() * zoom,
                                    layout.trimRight(tile) * zoom, layout.trimBottom(tile) * zoom);
                            graphics.setColor(row == selected.row() && col == selected.column()
                                    ? StudioVisuals.PURPLE : Color.WHITE);
                            graphics.fill(cell);
                            graphics.setColor(StudioVisuals.BORDER);
                            graphics.draw(cell);
                        }
                    }
                    if (image != null) {
                        int x = (getWidth() - image.getWidth()) / 2;
                        int y = overview + (getHeight() - overview - image.getHeight()) / 2;
                        graphics.drawImage(image, x, y, null);
                        graphics.drawRect(x, y, image.getWidth(), image.getHeight());
                    }
                } finally {
                    graphics.dispose();
                }
            }
        }
    }

    private TiledPosterDialog() {}
}
