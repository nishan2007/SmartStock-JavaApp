package ui.screens;

import ui.design.DeckersPalette;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.geom.Path2D;

import static ui.design.DeckersPalette.*;

/** Shared Swing controls for the screen editor and previews. */
final class DeckersTvUi {
    private DeckersTvUi() {}

    static JPanel row(LayoutManager layout) {
        var panel = new JPanel(layout);
        panel.setOpaque(false);
        return panel;
    }

    static JPanel bar() { return row(new BorderLayout(8, 0)); }

    static JPanel group(Component... children) {
        var panel = row(new FlowLayout(FlowLayout.TRAILING, 5, 0));
        for (var child : children) panel.add(child);
        return panel;
    }

    static JPanel card(LayoutManager layout, int padding) {
        JPanel panel = SalesTaskVisuals.card(layout);
        panel.setBorder(BorderFactory.createEmptyBorder(padding, padding, padding, padding));
        return panel;
    }

    static Border frame(Color color, int padding) {
        return BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(color),
                BorderFactory.createEmptyBorder(padding, padding, padding, padding));
    }

    static JButton button(String text, Color accent) {
        var button = SalesTaskVisuals.button(text, null, false);
        button.setFont(SalesTaskVisuals.font(Font.BOLD, 14));
        button.putClientProperty("taskAccent", accent);
        button.setBorder(BorderFactory.createEmptyBorder(8, 11, 8, 11));
        return button;
    }

    static JButton primary(String text) {
        var button = SalesTaskVisuals.button(text, null, true);
        button.setBorder(BorderFactory.createEmptyBorder(8, 16, 8, 16));
        button.putClientProperty("taskAccent", PURPLE);
        button.addPropertyChangeListener("enabled", e -> button.putClientProperty("taskAccent",
                button.isEnabled() ? PURPLE : border()));
        return button;
    }

    static JPanel banner() {
        var panel = new JPanel(new BorderLayout(9, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D)graphics.create();
                try {
                    SalesTaskVisuals.antialias(g);
                    int w = getWidth(), h = getHeight();
                    var band = new java.awt.geom.RoundRectangle2D.Double(0, 0, w, h, 13, 13);
                    g.setPaint(new GradientPaint(0, 0, DeckersTvArt.INK, w, 0, PURPLE));
                    g.fill(band);
                    g.clip(band);
                    g.setColor(withAlpha(MAGENTA, 44));
                    g.fillOval(w*55/100, -28, 125, 125);
                    g.setColor(withAlpha(DeckersTvArt.LILAC, 98));
                    g.rotate(-.34, w*.59, h*.5);
                    for (int i = 0; i < 4; i++) {
                        g.drawOval((int)(w*.59)-144-14*i, h/2-36-5*i, 288+28*i, 72+10*i);
                    }
                } finally { g.dispose(); }
            }
        };
        panel.setOpaque(false);
        panel.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 6));
        return panel;
    }

    static JButton icon(Control shape, String name) {
        var button = button("", PURPLE);
        button.setToolTipText(name);
        button.getAccessibleContext().setAccessibleName(name);
        button.setIcon(shape);
        return button;
    }

    static JLabel hint(String text) {
        JLabel label = DeckersSwing.totalLabel(text, false);
        label.setFont(label.getFont().deriveFont(13f));
        label.putClientProperty("html.disable", true);
        return label;
    }

    // The Windows native dropdown and table paints force a white fill in dark mode.
    static void combo(JComboBox<?> choice) {
        if (dark()) {
            choice.setUI(new javax.swing.plaf.basic.BasicComboBoxUI() {
                @Override protected JButton createArrowButton() {
                    var arrow = button("", PURPLE);
                    arrow.setIcon(SalesTaskVisuals.icon("down", muted(), 11));
                    arrow.setBorder(BorderFactory.createEmptyBorder(2, 3, 2, 3));
                    return arrow;
                }
            });
            choice.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(border()),
                    BorderFactory.createEmptyBorder(1, 5, 1, 1)));
        }
        choice.setBackground(fieldBackground());
        choice.setForeground(text());
    }

    static void watch(JTextField input, Runnable change) {
        input.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { change.run(); }
            public void removeUpdate(DocumentEvent e) { change.run(); }
            public void changedUpdate(DocumentEvent e) { change.run(); }
        });
    }

    static void tabs(JTabbedPane pane) {
        pane.setUI(new javax.swing.plaf.basic.BasicTabbedPaneUI() {
            @Override protected void installDefaults() {
                super.installDefaults();
                tabInsets = new Insets(7, 13, 7, 13);
                tabAreaInsets = new Insets(0, 0, 0, 0);
                selectedTabPadInsets = new Insets(0, 0, 0, 0);
                contentBorderInsets = new Insets(1, 0, 0, 0);
            }
            @Override protected void paintTabBackground(Graphics g, int p, int index,
                    int x, int y, int w, int h, boolean active) {
                g.setColor(active ? tileFill(PURPLE) : surface());
                g.fillRect(x, y, w, h);
            }
            @Override protected void paintTabBorder(Graphics g, int p, int index,
                    int x, int y, int w, int h, boolean active) {
                if (active) {
                    g.setColor(dark() ? DeckersTvArt.LILAC : PURPLE);
                    g.fillRect(x, y+h-3, w, 3);
                }
            }
            @Override protected void paintContentBorder(Graphics g, int p, int index) {
                if (index < 0) return;
                var tab = getTabBounds(index, new Rectangle());
                g.setColor(border());
                g.drawLine(0, tab.y + tab.height, pane.getWidth(), tab.y + tab.height);
            }
        });
        pane.setOpaque(true);
        pane.putClientProperty("SmartStock.preserveBackground", true);
        pane.setFont(SalesTaskVisuals.font(Font.BOLD, 14));
        pane.setFocusable(true);
        pane.setBackground(surface());
        pane.setForeground(text());
        pane.setMinimumSize(new Dimension(1, 1));
    }

    static JScrollPane scroll(JComponent content) {
        var scroll = new JScrollPane(content);
        if (content instanceof JTable table) scroll.setColumnHeaderView(table.getTableHeader());
        scroll.getViewport().setBackground(surface());
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        scroll.setMinimumSize(new Dimension(1, 1));
        return scroll;
    }

    /** Small vector marks remain sharp at high DPI and avoid relying on an installed symbol font. */
    enum Control implements Icon {
        TV, BACK, PLAY, PAUSE, NEXT, EXPAND, RESTORE, UP, DOWN, REFRESH, IDENTIFY, MORE;
        @Override public int getIconWidth() { return this == TV ? 42 : 18; }
        @Override public int getIconHeight() { return getIconWidth(); }

        @Override public void paintIcon(Component c, Graphics context, int x, int y) {
            var g = (Graphics2D)context.create();
            try {
                g.translate(x, y);
                g.scale(getIconWidth() / 18.0, getIconHeight() / 18.0);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(c.isEnabled() ? c.getForeground() : DeckersPalette.muted());
                g.setStroke(new BasicStroke(1.65f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                switch (this) {
                    case TV -> {
                        g.setPaint(new GradientPaint(2, 2, PURPLE, 18, 18, DeckersTvArt.INK));
                        g.fillRoundRect(0, 0, 18, 18, 5, 5);
                        g.setColor(ORANGE);
                        g.fillOval(11, 1, 6, 6);
                        g.setColor(Color.WHITE);
                        play(g);
                    }
                    case BACK, NEXT -> {
                        if (this == BACK) { g.translate(18,0); g.scale(-1,1); }
                        g.translate(-2,0);
                        play(g);
                        g.drawLine(16,4,16,14);
                    }
                    case PLAY -> play(g);
                    case PAUSE -> { g.fillRoundRect(4,3,4,12,2,2); g.fillRoundRect(10,3,4,12,2,2); }
                    case UP, DOWN -> {
                        if (this == DOWN) { g.translate(0,18); g.scale(1,-1); }
                        g.drawLine(9,3,9,15);
                        g.drawLine(4,8,9,3);
                        g.drawLine(14,8,9,3);
                    }
                    case EXPAND, RESTORE -> {
                        int a = this == EXPAND ? 2 : 6, b = 8 - a;
                        for (int i = 0; i < 4; i++) {
                            g.drawLine(a,a,b,a);
                            g.drawLine(a,a,a,b);
                            g.rotate(Math.PI/2,9,9);
                        }
                    }
                    case REFRESH -> {
                        g.drawArc(3,3,12,12,100,286);
                        g.drawLine(15,2,15,7);
                        g.drawLine(10,7,15,7);
                    }
                    case IDENTIFY -> {
                        g.drawRoundRect(1,3,16,10,2,2);
                        g.drawLine(6,16,12,16);
                        g.drawLine(9,13,9,16);
                    }
                    case MORE -> { for(int i : new int[]{2, 8, 14}) g.fillOval(i,8,3,3); }
                }
            } finally { g.dispose(); }
        }

        private static void play(Graphics2D g) {
            var path = new Path2D.Double();
            path.moveTo(5.5,3.6); path.lineTo(14,9); path.lineTo(5.5,14.4); path.closePath();
            g.fill(path);
        }
    }
}
