package ui.screens;

import ui.components.LoadingStatePanel;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableModel;
import java.awt.*;
import java.math.BigDecimal;

import static javax.swing.BorderFactory.*;
import static ui.design.DeckersPalette.*;
import static ui.screens.BalanceSheetUi.*;

final class ChangeBasketView extends JPanel {
    final JLabel status = label("Loading change basket...", 13, false);
    final JLabel store = label(" ", 13, false);
    final JLabel target = label(" ", 20, true);
    final JLabel counted = label(" ", 20, true);
    final JLabel variance = label(" ", 20, true);
    final JButton update = new JButton("Update Change");
    final JButton clear = button("Clear Qty");
    final JButton refresh = button("Refresh");
    final JButton history = button("History");
    final JButton back = button("Main Menu");
    final LoadingStatePanel loading = new LoadingStatePanel();
    final JTable table;
    private boolean balanced;

    ChangeBasketView(TableModel model) {
        super(new BorderLayout());
        putClientProperty("SmartStock.preserveThemeColors", true);
        style(this, () -> setBackground(background()));
        table = new JTable(model) {
            @Override public Component prepareEditor(javax.swing.table.TableCellEditor editor, int row, int column) {
                Component component = super.prepareEditor(editor, row, column);
                if (component instanceof JTextField field) {
                    field.setBackground(fieldBackground());
                    field.setForeground(text());
                    field.setCaretColor(text());
                    field.setBorder(createLineBorder(CORAL, 2));
                    field.selectAll();
                }
                return component;
            }
        };
        update.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
        update.setRolloverEnabled(true);
        update.setForeground(Color.WHITE);
        update.setBorder(createEmptyBorder(11,26,11,26));
        style(update, this::styleUpdate);
        update.getModel().addChangeListener(e -> styleUpdate());
        JPanel body = new JPanel(new BorderLayout(0, 14));
        body.setOpaque(false);
        body.setBorder(createEmptyBorder(16, 16, 16, 16));
        body.add(header(), BorderLayout.NORTH);
        body.add(counter());
        JPanel footer = panel();
        footer.add(status);
        footer.add(loading, BorderLayout.WEST);
        footer.add(update, BorderLayout.EAST);
        body.add(footer, BorderLayout.SOUTH);
        add(page(body, 720, 600));
    }

    private void styleUpdate() {
        update.setBackground(update.getModel().isRollover() ? blend(PRIMARY_RED, Color.BLACK, .15) : PRIMARY_RED);
    }

    @Override public void updateUI() {
        super.updateUI();
        refreshStyles(this);
    }

    private JPanel header() {
        JPanel header = panel();
        var resource = getClass().getResource("/ICONS/MainMenuBalanceDraw.png");
        if (resource != null) {
            Image image = new ImageIcon(resource).getImage().getScaledInstance(44, 44, Image.SCALE_SMOOTH);
            header.add(new JLabel(new ImageIcon(image)), BorderLayout.WEST);
        }
        JPanel identity = new JPanel(new BorderLayout());
        identity.setOpaque(false);
        identity.add(label("Change Basket", 27, true), BorderLayout.NORTH);
        identity.add(store);
        header.add(identity);
        JPanel actions = new JPanel(new GridBagLayout());
        actions.setOpaque(false);
        actions.add(refresh);
        actions.add(Box.createHorizontalStrut(9));
        actions.add(history);
        actions.add(Box.createHorizontalStrut(9));
        actions.add(back);
        header.add(actions, BorderLayout.EAST);
        return header;
    }

    private JPanel counter() {
        JPanel card = new JPanel(new BorderLayout(0, 14));
        style(card, () -> {
            card.setBackground(surface());
            card.setBorder(createCompoundBorder(createMatteBorder(3, 0, 0, 0, CORAL),
                    createCompoundBorder(createMatteBorder(0, 1, 1, 1, border()), createEmptyBorder(14,14,14,14))));
        });
        JPanel top = new JPanel(new BorderLayout(0, 12));
        top.setOpaque(false);
        JPanel heading = panel();
        heading.add(label("Basket cash", 20, true));
        heading.add(clear, BorderLayout.EAST);
        top.add(heading, BorderLayout.NORTH);
        JPanel summary = new JPanel(new GridLayout(1, 3));
        style(summary, () -> {
            summary.setBackground(tableHeader(CORAL));
            summary.setBorder(createCompoundBorder(createLineBorder(sectionBorder(CORAL)), createEmptyBorder(12,0,12,0)));
        });
        summary.add(metric("Target", target));
        summary.add(metric("Counted", counted));
        summary.add(metric("Short / Extra", variance));
        style(variance, this::styleVariance);
        top.add(summary);
        card.add(top, BorderLayout.NORTH);
        card.add(countTable());
        return card;
    }

    private JPanel metric(String caption, JLabel value) {
        JPanel item = new JPanel(new BorderLayout(0, 3));
        item.setOpaque(false);
        style(item, () -> item.setBorder(createCompoundBorder(
                createMatteBorder(0, value == target ? 0 : 1, 0, 0, sectionBorder(CORAL)),
                createEmptyBorder(0, 16, 0, 16))));
        item.add(label(caption, 13, false), BorderLayout.NORTH);
        item.add(value);
        value.addPropertyChangeListener("text", e -> value.setToolTipText(value.getText()));
        return item;
    }

    void showVariance(BigDecimal difference, String formatted) {
        balanced = difference.signum() == 0;
        variance.setText(balanced ? "Balanced" : (difference.signum() < 0 ? "Short " : "Extra ") + formatted);
        styleVariance();
    }

    private void styleVariance() {
        variance.setForeground(balanced ? (dark() ? new Color(128,225,148) : new Color(24,122,38)) : accent());
    }

    private JPanel countTable() {
        var header = table.getTableHeader();
        header.setReorderingAllowed(false);
        header.setPreferredSize(new Dimension(0, 35));
        header.setDefaultRenderer(new BasketRenderer());
        table.setDefaultRenderer(Object.class, new BasketRenderer());
        table.setDefaultRenderer(Integer.class, new BasketRenderer());
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] widths = {350, 300, 350};
        for (int i = 0; i < widths.length; i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        JPanel grid = new JPanel(new BorderLayout()) {
            @Override public void doLayout() {
                super.doLayout();
                int rows = table.getRowCount();
                if (rows == 0) return;
                int height = table.getHeight() / rows;
                if (height > 0 && table.getRowHeight() != height) table.setRowHeight(height);
                int lastHeight = height + table.getHeight() % rows;
                if (lastHeight > 0 && table.getRowHeight(rows-1) != lastHeight)
                    table.setRowHeight(rows-1, lastHeight);
            }
        };
        style(grid, () -> {
            DeckersSwing.styleTable(table, CORAL);
            table.setShowGrid(true);
            grid.setBackground(surface());
            grid.setBorder(createLineBorder(sectionBorder(CORAL)));
        });
        grid.add(header, BorderLayout.NORTH);
        grid.add(table);
        return grid;
    }

    Object displayedQuantity(int row) {
        // On Escape Swing clears the editor before it clears the editing row.
        if (table.isEditing() && table.getEditingRow() == row && table.getEditorComponent() instanceof JTextField field)
            return field.getText();
        return table.getModel().getValueAt(row, 1);
    }

    void onQuantityEdit(Runnable preview) {
        DefaultCellEditor editor = (DefaultCellEditor) table.getDefaultEditor(Integer.class);
        JTextField input = (JTextField) editor.getComponent();
        input.setHorizontalAlignment(JTextField.CENTER);
        editor.setClickCountToStart(1);
        table.getColumnModel().getColumn(1).setCellEditor(editor);
        input.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { if (table.isEditing()) preview.run(); }
            @Override public void removeUpdate(DocumentEvent e) { if (table.isEditing()) preview.run(); }
            @Override public void changedUpdate(DocumentEvent e) {}
        });
        table.addPropertyChangeListener("tableCellEditor", e -> {
            if (e.getNewValue() == null) preview.run();
        });
    }

    private static final class BasketRenderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                  boolean focus, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focus, row, column);
            boolean header = row < 0;
            boolean total = row == table.getRowCount() - 1;
            setHorizontalAlignment(column == 0 ? LEFT : column == 1 ? CENTER : RIGHT);
            setFont(header ? table.getTableHeader().getFont() : total ? table.getFont().deriveFont(Font.BOLD) : table.getFont());
            setForeground(header ? muted() : text());
            setBackground(header || total || selected ? tableHeader(CORAL) : surface());
            if (column == 1 && !header && !total) {
                int width = table.getColumnModel().getColumn(column).getWidth();
                int x = Math.max(4, (width - 132) / 2);
                int y = Math.max(2, (table.getRowHeight() - 28) / 2);
                setBorder(createCompoundBorder(createEmptyBorder(y,x,y,x), createLineBorder(focus ? CORAL : border())));
            } else {
                setBorder(createCompoundBorder(header ? createMatteBorder(0,0,1,1,sectionBorder(CORAL)) : null,
                        createEmptyBorder(0,16,0,16)));
            }
            return this;
        }
    }
}
