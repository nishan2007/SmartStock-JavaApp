package ui.screens;

import ui.design.DeckersSwing;
import ui.helpers.ThemeManager;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.util.Arrays;

import static javax.swing.BorderFactory.*;
import static ui.design.DeckersPalette.*;

/** Common desktop presentation for the balance sheet and both cash counters. */
final class BalanceSheetUi {
    private BalanceSheetUi() {}

    static JPanel row(Component... items) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        p.setOpaque(false);
        for (Component item : items) p.add(item);
        return p;
    }

    static JPanel panel() {
        JPanel p = new JPanel(new BorderLayout(10, 10));
        p.setOpaque(false);
        return p;
    }

    static void style(JComponent component, Runnable apply) {
        apply.run();
        component.putClientProperty("BalanceSheet.style", apply);
    }

    static boolean roomy(Component child) {
        if (SwingUtilities.getAncestorOfClass(BalanceDrawView.class, child) instanceof BalanceDrawView draw)
            return draw.isSpacious();
        return SwingUtilities.getAncestorOfClass(BalanceSheetView.class, child) instanceof BalanceSheetView view
                && view.isSpacious();
    }

    // Swing may reuse a UI delegate when switching themes, so a "UI" change event isn't reliable.
    static void refreshStyles(Component component) {
        if (component instanceof JComponent c && c.getClientProperty("BalanceSheet.style") instanceof Runnable apply) {
            if (c instanceof JButton || c instanceof JLabel) {
                Font base = (Font) c.getClientProperty("BalanceSheet.baseFont");
                if (base == null) {
                    base = c.getFont();
                    c.putClientProperty("BalanceSheet.baseFont", base);
                }
                float larger = base.getSize() >= 18 ? 4f : 2f;
                c.setFont(roomy(c) ? base.deriveFont(base.getSize2D() + larger) : base);
            }
            apply.run();
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) refreshStyles(child);
        }
    }

    static JLabel label(String text, int size, boolean bold) {
        JLabel l = new JLabel(text);
        l.setFont(new Font(Font.SANS_SERIF, bold ? Font.BOLD : Font.PLAIN, size));
        l.putClientProperty("SmartStock.preserveForeground", true);
        style(l, () -> l.setForeground(bold ? text() : muted()));
        return l;
    }

    static final Color PRIMARY_RED = blend(CORAL, Color.BLACK, .20);

    static Color accent() {
        return dark() ? blend(CORAL, Color.WHITE, .4) : blend(CORAL, Color.BLACK, .34);
    }

    enum ButtonStyle { DEFAULT, OUTLINE, PRIMARY, LINK }

    static JButton button(String name) {
        return button(name, ButtonStyle.DEFAULT);
    }

    static JButton button(String name, ButtonStyle style) {
        JButton b = new JButton(name);
        b.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setRolloverEnabled(true);
        b.putClientProperty("SmartStock.preserveThemeColors", true);
        Runnable paint = () -> {
            boolean selected = b.isSelected();
            boolean primary = style == ButtonStyle.PRIMARY;
            boolean outline = style == ButtonStyle.OUTLINE;
            boolean link = style == ButtonStyle.LINK;
            Color edge = primary ? PRIMARY_RED : outline ? CORAL : border();
            Color fill = primary ? PRIMARY_RED : b.getModel().isRollover() ? tileHover(CORAL) : surface();
            b.setBackground(fill);
            b.setForeground(primary ? Color.WHITE : link || selected || outline ? accent() : text());
            int padding = b.getFont().getSize() >= 15 ? 16 : 11;
            var frame = createCompoundBorder(createLineBorder(edge), new EmptyBorder(8, padding, 8, padding));
            if (selected) frame = createCompoundBorder(createMatteBorder(0, 0, 3, 0, CORAL),
                    createCompoundBorder(createMatteBorder(1, 1, 0, 1, border()), new EmptyBorder(8, padding, 6, padding)));
            b.setBorder(link ? createEmptyBorder(0, 8, 0, 0) : frame);
            ThemeManager.ensureReadableButtonColors(b);
        };
        style(b, paint);
        b.getModel().addChangeListener(e -> paint.run());
        return b;
    }

    static JPanel section(String title, Component body, Component... actions) {
        JPanel card = panel();
        card.setOpaque(true);
        card.putClientProperty("SmartStock.preserveBackground", true);
        style(card, () -> {
            card.setBackground(surface());
            var frame = createCompoundBorder(createLineBorder(border()),
                    roomy(card) ? new EmptyBorder(16, 18, 16, 18) : new EmptyBorder(12, 14, 12, 14));
            card.setBorder(title.equals("Cash count") ?
                    createCompoundBorder(createMatteBorder(3,0,0,0,CORAL), frame) : frame);
        });
        JPanel header = panel();
        header.add(label(title, 19, true), BorderLayout.CENTER);
        if (actions.length > 0) header.add(row(actions), BorderLayout.EAST);
        card.add(header, BorderLayout.NORTH);
        card.add(body, BorderLayout.CENTER);
        return card;
    }

    static JPanel columns(Component left, Component right) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.BOTH;
        c.weighty = 1;
        for (Component child : new Component[]{left, right}) {
            JPanel slot = panel();
            slot.setPreferredSize(new Dimension(0, 0));
            slot.setMinimumSize(new Dimension(0, 0));
            slot.add(child);
            c.weightx = child == left ? .565 : .435;
            c.insets = child == left ? new Insets(0,0,0,7) : new Insets(0,7,0,0);
            p.add(slot,c);
        }
        return p;
    }

    /** Avoid squeezing the controls into unusable rows on short or scaled displays. */
    static JScrollPane page(Component content, int width, int height) {
        JPanel page = new JPanel(new BorderLayout()) {
            @Override public Dimension getPreferredSize() {
                Dimension extent = getParent() instanceof JViewport vp ? vp.getExtentSize() : new Dimension();
                return new Dimension(Math.max(width, extent.width), Math.max(height, extent.height));
            }
        };
        page.setOpaque(false);
        page.add(content);
        JScrollPane scroll = new JScrollPane(page);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        scroll.getHorizontalScrollBar().setUnitIncrement(24);
        return scroll;
    }

    static void styleTable(JTable table, int... amounts) {
        table.getTableHeader().setReorderingAllowed(false);
        table.setRowSelectionAllowed(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.putClientProperty("terminateEditOnFocusLost", true);
        style(table, () -> {
            DeckersSwing.styleTable(table, CORAL);
            table.setGridColor(border());
            boolean large = roomy(table);
            if (large) {
                table.setFont(table.getFont().deriveFont(16f));
                table.setRowHeight(42);
            }
            table.getTableHeader().setPreferredSize(new Dimension(1, large ? 36 : 30));
        });
        TableCellRenderer head = new Cell(true, amounts);
        TableCellRenderer body = new Cell(false, amounts);
        table.getTableHeader().setDefaultRenderer(head);
        table.setDefaultRenderer(Object.class, body);
        table.setDefaultRenderer(Integer.class, body);
        for (int col = 0; col < table.getColumnCount(); col++) {
            var column = table.getColumnModel().getColumn(col);
            column.setPreferredWidth(col == 0 ? 220 : 115);
        }
    }

    static JScrollPane tablePane(JTable table, int... amounts) {
        styleTable(table, amounts);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setMinimumSize(new Dimension(0, 0));
        style(scroll, () -> scroll.setBorder(createLineBorder(border())));
        return scroll;
    }

    static JScrollPane countPane(JTable table) {
        return countPane(table, true, 1, 2);
    }

    static JScrollPane countPane(JTable table, boolean blankIsZero, int... amounts) {
        JScrollPane pane = tablePane(table, amounts);
        table.getColumnModel().getColumn(0).setPreferredWidth(140);
        JTextField quantity = new JTextField();
        quantity.setHorizontalAlignment(Boolean.TRUE.equals(table.getClientProperty("BalanceDraw.notes"))
                ? JTextField.CENTER : JTextField.RIGHT);
        quantity.getAccessibleContext().setAccessibleName("Note quantity");
        DefaultCellEditor editor = new DefaultCellEditor(quantity) {
            @Override public Component getTableCellEditorComponent(JTable t, Object value,
                    boolean selected, int row, int column) {
                super.getTableCellEditorComponent(t, value, selected, row, column);
                DeckersSwing.styleField(quantity);
                quantity.setBorder(createCompoundBorder(createLineBorder(CORAL), new EmptyBorder(0, 7, 0, 7)));
                quantity.getAccessibleContext().setAccessibleName(t.getValueAt(row, 0) + " note quantity");
                quantity.selectAll();
                if (EventQueue.getCurrentEvent() instanceof java.awt.event.MouseEvent) {
                    SwingUtilities.invokeLater(quantity::selectAll);
                }
                return quantity;
            }

            @Override public Object getCellEditorValue() {
                String value = quantity.getText().trim();
                return value.isBlank() ? (blankIsZero ? "0" : null) : value;
            }
        };
        editor.setClickCountToStart(1);
        table.getColumnModel().getColumn(1).setCellEditor(editor);
        pane.getViewport().addChangeListener(event -> {
            int rows = table.getRowCount();
            if (rows == 0) return;
            int height = Math.max(26, Math.min(80, pane.getViewport().getExtentSize().height / rows));
            if (height != table.getRowHeight()) table.setRowHeight(height);
        });
        return pane;
    }

    // Drafts may contain raw input from the web or another register. Never count a bad value as zero.
    static int quantity(Object input) {
        try {
            return Integer.parseInt(String.valueOf(input).trim());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    static void neutralBanner(JLabel label) {
        style(label, () -> {
            label.setOpaque(true);
            label.setBorder(new EmptyBorder(8, 12, 8, 12));
            label.setBackground(tableHeader(CORAL));
            label.setForeground(muted());
        });
    }

    static void banner(JLabel l, boolean balanced) {
        Color tone = balanced ? new Color(31, 146, 67) : CORAL;
        style(l, () -> {
            l.setOpaque(true);
            l.setBackground(blend(surface(), tone, dark() ? .22 : .13));
            l.setForeground(dark() ? blend(tone, Color.WHITE, .55) : blend(tone, Color.BLACK, .37));
            l.setBorder(new EmptyBorder(8, 12, 8, 12));
        });
    }

    static final class Metric extends JPanel {
        final JLabel caption;
        final JLabel value = label("—", 20, true);

        Metric(String name) {
            super(new BorderLayout(0, 3));
            setOpaque(false);
            setBorder(new EmptyBorder(9, 14, 9, 14));
            caption = label(name, 13, false);
            add(caption, BorderLayout.NORTH);
            add(value, BorderLayout.CENTER);
        }

        void showAmount(String amount) {
            value.setText(amount);
            value.setToolTipText(amount);
        }
    }

    static JPanel strip(Metric... metrics) {
        JPanel strip = new JPanel(new GridLayout(1, metrics.length));
        strip.putClientProperty("SmartStock.preserveBackground", true);
        style(strip, () -> {
            strip.setBackground(tableHeader(CORAL));
            strip.setBorder(createLineBorder(sectionBorder(CORAL)));
        });
        for (Metric metric : metrics) strip.add(metric);
        return strip;
    }

    private static final class Cell extends DefaultTableCellRenderer {
        private final boolean heading;
        private final int[] amounts;

        Cell(boolean heading, int[] amounts) {
            this.heading = heading;
            this.amounts = amounts;
            putClientProperty("html.disable", true);
        }

        @Override public Component getTableCellRendererComponent(JTable table, Object value,
                 boolean selected, boolean focus, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focus, row, column);
            boolean total = !heading && ("TOTAL".equals(table.getValueAt(row, 0))
                    || "Counted".equals(table.getValueAt(row, 0)));
            boolean editable = !heading && table.isEnabled() && table.isCellEditable(row, column);
            boolean notes = Boolean.TRUE.equals(table.getClientProperty("BalanceDraw.notes"));
            boolean center = notes && !total && (column == 1 || table.getColumnCount() == 4 && column > 1);
            setHorizontalAlignment(center ? CENTER : Arrays.binarySearch(amounts, column) >= 0 ? RIGHT : LEFT);
            int size = table.getFont().getSize() + (table.getWidth() >= 520 ? 1 : 0);
            setFont(table.getFont().deriveFont(total || heading ? Font.BOLD : Font.PLAIN, heading ? size - 1f : size));
            if (!selected) {
                setBackground(heading ? tableHeader(CORAL) : total ? tileHover(CORAL) : surface());
                setForeground(text());
            }
            if (editable && value != null && quantity(value) < 0) {
                setForeground(dark() ? blend(CORAL, Color.WHITE, .55) : blend(CORAL, Color.BLACK, .37));
                setBackground(tileHover(CORAL));
            }
            int x = notes ? Math.max(6, (table.getColumnModel().getColumn(column).getWidth() - 160) / 2) : 6;
            int y = notes ? Math.max(3, (table.getRowHeight() - 38) / 2) : 3;
            setBorder(editable
                ? createCompoundBorder(new EmptyBorder(y, x, y, notes ? x : 2),
                    createCompoundBorder(createLineBorder(focus ? CORAL : border()), new EmptyBorder(0,6,0,6)))
                : new EmptyBorder(0, 8, 0, 8));
            String text = getText();
            setToolTipText(text != null && getFontMetrics(getFont()).stringWidth(text) + 16 >
                    table.getColumnModel().getColumn(column).getWidth() ? text : null);
            return this;
        }
    }
}
