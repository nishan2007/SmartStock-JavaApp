package ui.screens;

import managers.CompanyCustomizationManager;
import services.PriceTagPrintService;
import services.PriceTagPrintService.PriceTagItem;
import services.SharedLabelPrinting;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A print-only dialog for an already saved receipt. */
final class ReceivingLabelsDialog extends JDialog {
    private static final int LABEL_COUNT = 3;
    private static final int MAX_BATCH_SIZE = 200;

    record Line(String displayName, PriceTagItem item, int receivedQuantity) { }

    private final List<Line> lines;
    private final JTable table;
    private final DefaultTableModel model = new DefaultTableModel(
            new Object[]{"Item", "SKU / Code", "Units Received", "Labels to Print"}, 0) {
        @Override public boolean isCellEditable(int row, int column) {
            return column == LABEL_COUNT;
        }
    };
    private final JComboBox<CompanyCustomizationManager.PriceTagTemplateSettings> templates = new JComboBox<>();
    private final JLabel status = new JLabel("Loading price-tag templates…");
    private final JButton retry = new JButton("Reload Templates");
    private final JButton print = new JButton("Print Labels");
    private final JButton close = new JButton("Close");

    ReceivingLabelsDialog(JFrame owner, String receiveId, List<Line> lines) {
        super(owner, "Print Received Inventory Labels", true);
        this.lines = List.copyOf(lines);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JPanel content = new JPanel(new BorderLayout(10, 10));
        content.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        JPanel header = new JPanel(new GridLayout(0, 1, 0, 4));
        header.add(new JLabel("Inventory added successfully. Receive ID " + receiveId));
        header.add(new JLabel("Edit Labels to Print for each item. Enter 0 to skip an item."));
        content.add(header, BorderLayout.NORTH);

        for (Line line : this.lines) {
            model.addRow(new Object[]{line.displayName(), line.item().sku(),
                    line.receivedQuantity(), line.receivedQuantity()});
        }
        table = new JTable(model);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        DeckersSwing.styleTable(table, DeckersPalette.LIME);
        table.getColumnModel().getColumn(0).setPreferredWidth(245);
        table.getColumnModel().getColumn(LABEL_COUNT).setCellEditor(new DefaultCellEditor(new JTextField()));
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(580, Math.min(270, 32 + 30 * lines.size())));
        content.add(scroll, BorderLayout.CENTER);

        templates.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                     boolean selected, boolean hasFocus) {
                String label = value instanceof CompanyCustomizationManager.PriceTagTemplateSettings template
                        ? template.name() + " — " + template.widthInches() + " × " + template.heightInches() + " in"
                        : "";
                return super.getListCellRendererComponent(list, label, index, selected, hasFocus);
            }
        });
        JPanel footer = new JPanel(new BorderLayout(8, 8));
        JPanel templateControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JLabel templateLabel = new JLabel("Template");
        templateLabel.setLabelFor(templates);
        templateControls.add(templateLabel);
        templateControls.add(templates);
        templateControls.add(retry);
        footer.add(templateControls, BorderLayout.NORTH);
        footer.add(status, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        DeckersSwing.styleUtilityButton(print, DeckersPalette.LIME);
        actions.add(close);
        actions.add(print);
        footer.add(actions, BorderLayout.SOUTH);
        content.add(footer, BorderLayout.SOUTH);

        retry.addActionListener(e -> loadTemplates());
        close.addActionListener(e -> dispose());
        print.addActionListener(e -> printLabels());
        setContentPane(content);
        getRootPane().setDefaultButton(print);
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(owner);
        loadTemplates();
    }

    private void loadTemplates() {
        print.setEnabled(false);
        retry.setEnabled(false);
        status.setText("Loading price-tag templates…");
        UiTaskRunner.submit(this, "receiving-labels.templates", CompanyCustomizationManager::loadPriceTagTemplateSettings,
                settings -> {
                    templates.removeAllItems();
                    settings.forEach(templates::addItem);
                    print.setEnabled(!settings.isEmpty());
                    retry.setEnabled(settings.isEmpty());
                    status.setText(settings.isEmpty() ? "No price-tag templates are available." : " ");
                }, failure -> {
                    status.setText("Could not load price-tag templates.");
                    retry.setEnabled(true);
                    JOptionPane.showMessageDialog(this, failure.getMessage(), "Price-Tag Templates", JOptionPane.ERROR_MESSAGE);
                });
    }

    private void printLabels() {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
            return;
        }
        var template = templates.getItemAt(templates.getSelectedIndex());
        if (template == null) {
            return;
        }
        try {
            boolean sharedPrinter = SharedLabelPrinting.usesSharedPrinter();
            int batchLimit = sharedPrinter
                    ? Math.min(MAX_BATCH_SIZE, SharedLabelPrinting.MAX_ROWS_PER_JOB * template.labelsAcross())
                    : MAX_BATCH_SIZE;
            int[] remaining = new int[lines.size()];
            List<PriceTagItem> batch = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                int quantity = labelQuantity(model.getValueAt(i, LABEL_COUNT), lines.get(i).displayName());
                int inBatch = Math.min(quantity, batchLimit - batch.size());
                batch.addAll(Collections.nCopies(inBatch, lines.get(i).item()));
                remaining[i] = quantity - inBatch;
            }
            if (batch.isEmpty()) {
                throw new IllegalArgumentException("Enter at least one label to print.");
            }
            boolean more = java.util.Arrays.stream(remaining).anyMatch(quantity -> quantity > 0);
            if (more && JOptionPane.showConfirmDialog(this,
                    "Print the first " + batch.size() + " labels? The remaining counts will stay in the table.",
                    "Print Label Batch", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
                return;
            }
            if (sharedPrinter) {
                setPrinting(true);
                UiTaskRunner.submit(this, "receiving-labels.print",
                        () -> PriceTagPrintService.printOnSharedPrinter(batch, template),
                        message -> {
                            setPrinting(false);
                            JOptionPane.showMessageDialog(this, message, "Print Labels", JOptionPane.INFORMATION_MESSAGE);
                            batchSubmitted(remaining, more);
                        }, failure -> {
                            setPrinting(false);
                            showPrintError(failure);
                        });
            } else if (PriceTagPrintService.printWithPrinterDialog(this, batch, template)) {
                batchSubmitted(remaining, more);
            }
        } catch (Exception ex) {
            showPrintError(ex);
        }
    }

    static int labelQuantity(Object value, String itemName) {
        try {
            int quantity = Integer.parseInt(String.valueOf(value).trim());
            if (quantity >= 0) {
                return quantity;
            }
        } catch (NumberFormatException ignored) {
            // Report invalid and out-of-range values together.
        }
        throw new IllegalArgumentException("Enter a nonnegative whole number of labels for " + itemName + ".");
    }

    private void setPrinting(boolean printing) {
        print.setEnabled(!printing);
        close.setEnabled(!printing);
        table.setEnabled(!printing);
        templates.setEnabled(!printing);
        setDefaultCloseOperation(printing ? DO_NOTHING_ON_CLOSE : DISPOSE_ON_CLOSE);
        status.setText(printing ? "Sending labels to the shared printer…" : " ");
    }

    private void batchSubmitted(int[] remaining, boolean more) {
        if (!more) {
            dispose();
            return;
        }
        for (int row = 0; row < remaining.length; row++) {
            model.setValueAt(remaining[row], row, LABEL_COUNT);
        }
        status.setText("Batch submitted. Print again to continue with the remaining labels.");
    }

    private void showPrintError(Throwable failure) {
        JOptionPane.showMessageDialog(this, "Could not print labels.\n" + failure.getMessage(),
                "Print Labels", JOptionPane.ERROR_MESSAGE);
    }
}
