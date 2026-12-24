package ui.screens;

import services.DeckersTvStyle;
import services.DeckersTvStyle.Design;
import services.DeckersTvStyle.Pace;
import services.DeckersTvStyle.Transition;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.*;
import java.util.EnumMap;

import static ui.design.DeckersPalette.*;
import static ui.screens.DeckersTvUi.*;

/** Each change is a local draft until the operator saves the screen. */
final class DeckersTvAppearance extends JPanel {
    private final EnumMap<Design, AbstractButton> designs = new EnumMap<>(Design.class);
    private final JComboBox<Transition> transition = new JComboBox<>(Transition.values());
    private final JComboBox<Pace> pace = new JComboBox<>(Pace.values());
    private final JCheckBox shuffle = new JCheckBox("Shuffle products");
    private final JCheckBox price = new JCheckBox("Show price");
    private final JTextField caption = new JTextField();
    private final JPanel samples = row(new GridLayout(2, 3, 6, 6));
    private final JPanel captionRow = bar();
    private final JLabel counter = hint("0 / 60");
    private final JLabel artHelp = hint("Approved artwork is displayed exactly as supplied.");
    private final JButton reset = button("Reset", PURPLE);
    private final Runnable changed;
    private boolean syncing;
    private boolean catalog;

    DeckersTvAppearance(Runnable changed) {
        super(new BorderLayout());
        this.changed = changed;
        setOpaque(false);
        var form = row(new GridBagLayout());
        var c = new GridBagConstraints();
        c.gridx = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(5, 6, 4, 6);
        var group = new ButtonGroup();
        var top = bar();
        var mix = new JRadioButton("Studio mix   ·   Rotate all six designs");
        mix.setFont(DeckersSwing.metaLabel("").getFont());
        mix.setOpaque(false);
        mix.setForeground(text());
        mix.addActionListener(e -> fire());
        group.add(mix);
        designs.put(Design.MIX, mix);
        top.add(mix);
        top.add(reset, BorderLayout.EAST);
        reset.addActionListener(e -> {
            DeckersTvStyle old = value();
            setStyle(catalog ? new DeckersTvStyle(old.design(), null, null, false, old.hidePrice(), old.caption())
                    : DeckersTvStyle.DEFAULT);
            fire();
        });
        top.add(artHelp, BorderLayout.WEST);
        form.add(top, c);
        for (Design design : Design.values()) {
            if (design == Design.MIX) continue;
            var button = new JToggleButton(design.toString(), new Sample(design));
            button.setUI(new javax.swing.plaf.basic.BasicToggleButtonUI());
            button.setOpaque(true);
            button.setHorizontalAlignment(SwingConstants.LEADING);
            button.setIconTextGap(7);
            button.setFont(mix.getFont());
            button.setForeground(text());
            button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            button.setPreferredSize(new Dimension(124, 49));
            button.setToolTipText("Preview " + design);
            button.addActionListener(e -> fire());
            group.add(button);
            designs.put(design, button);
            samples.add(button);
        }
        form.add(samples, c);
        var controls = row(new GridLayout(1, 2, 10, 0));
        controls.add(field("Transition", transition));
        controls.add(field("Speed", pace));
        form.add(controls, c);
        transition.addActionListener(e -> fire());
        pace.addActionListener(e -> fire());
        var options = row(new GridLayout(1, 2, 8, 0));
        for (var option : new JCheckBox[]{shuffle, price}) {
            option.setOpaque(false);
            option.setForeground(text());
            option.setFont(mix.getFont());
            option.addActionListener(e -> fire());
            options.add(option);
        }
        form.add(options, c);
        DeckersSwing.styleField(caption);
        caption.setToolTipText("Optional short message for every product on this screen");
        ((AbstractDocument)caption.getDocument()).setDocumentFilter(new CaptionFilter());
        caption.getAccessibleContext().setAccessibleName("Screen caption");
        captionRow.add(DeckersSwing.metaLabel("Caption"), BorderLayout.WEST);
        captionRow.add(caption);
        captionRow.add(counter, BorderLayout.EAST);
        captionRow.setPreferredSize(new Dimension(1, 31));
        form.add(captionRow, c);
        watch(caption, this::fire);
        var container = row(new BorderLayout());
        container.add(form, BorderLayout.NORTH);
        add(scroll(container));
        setStyle(DeckersTvStyle.DEFAULT);
        setCatalog(false);
    }

    private static JPanel field(String text, JComboBox<?> input) {
        var field = bar();
        var label = DeckersSwing.metaLabel(text);
        label.setLabelFor(input);
        combo(input);
        input.setFont(hint("").getFont());
        input.setPreferredSize(new Dimension(112, 31));
        field.add(label, BorderLayout.WEST);
        field.add(input);
        return field;
    }

    void setCatalog(boolean value) {
        catalog = value;
        artHelp.setVisible(value);
        designs.get(Design.MIX).setVisible(!value);
        samples.setVisible(!value);
        price.setVisible(!value);
        captionRow.setVisible(!value);
        revalidate();
        repaint();
    }

    void setStyle(DeckersTvStyle style) {
        syncing = true;
        designs.get(style.design()).setSelected(true);
        transition.setSelectedItem(style.transition());
        pace.setSelectedItem(style.pace());
        shuffle.setSelected(style.shuffle());
        price.setSelected(!style.hidePrice());
        caption.setText(style.caption());
        syncing = false;
        decorate();
    }

    DeckersTvStyle value() {
        var design = designs.entrySet().stream().filter(e -> e.getValue().isSelected())
                .map(java.util.Map.Entry::getKey).findFirst().orElse(Design.MIX);
        return new DeckersTvStyle(design, (Transition)transition.getSelectedItem(), (Pace)pace.getSelectedItem(),
                shuffle.isSelected(), !price.isSelected(), caption.getText());
    }

    private void fire() {
        if (syncing) return;
        decorate();
        changed.run();
    }

    private void decorate() {
        for (var entry : designs.entrySet()) {
            if (entry.getKey() == Design.MIX) continue;
            var button = entry.getValue();
            boolean active = button.isSelected();
            button.setBackground(active ? tilePressed(PURPLE) : surface());
            button.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(active ? (dark() ? DeckersTvArt.LILAC : PURPLE) : border(), active ? 2 : 1),
                    BorderFactory.createEmptyBorder(2, active ? 5 : 6, 2, 3)));
        }
        pace.setEnabled(transition.getSelectedItem() != Transition.OFF);
        int n = caption.getText().codePointCount(0, caption.getText().length());
        counter.setText(n + " / " + DeckersTvStyle.CAPTION_LIMIT);
        counter.setForeground(n == DeckersTvStyle.CAPTION_LIMIT ? CORAL : muted());
    }

    private record Sample(Design design) implements Icon {
        public int getIconWidth() { return 48; }
        public int getIconHeight() { return 32; }
        public void paintIcon(Component c, Graphics context, int x, int y) {
            var g = (Graphics2D)context.create();
            try {
                g.translate(x, y);
                g.clipRect(0, 0, 48, 32);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.scale(.032, .032);
                boolean left = design == Design.CITRUS || design == Design.TIDE || design == Design.MIDNIGHT;
                int cx = left ? 390 : 1110, tx = left ? 820 : 100;
                var palette = DeckersTvArt.palette(design);
                DeckersTvArt.background(g, design, 1500, 1000, cx, 500, 320);
                g.setColor(palette.text());
                g.fillRoundRect(tx, 280, 570, 74, 48, 48);
                g.fillRoundRect(tx, 414, 400, 74, 48, 48);
                g.setColor(design == Design.CITRUS ? DeckersTvArt.INK : palette.price());
                g.fillRoundRect(tx, 635, 320, 120, 48, 48);
                g.rotate(left ? -.11 : .09, cx, 500);
                g.setColor(Color.WHITE);
                g.fillRoundRect(cx-247, 225, 494, 550, 72, 72);
                g.setColor(palette.accent());
                g.fillOval(cx-145, 355, 290, 290);
            } finally { g.dispose(); }
        }
    }

    private static final class CaptionFilter extends DocumentFilter {
        @Override public void insertString(FilterBypass fb, int offset, String text, AttributeSet attrs)
                throws BadLocationException {
            replace(fb, offset, 0, text, attrs);
        }

        @Override public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
                throws BadLocationException {
            var doc = fb.getDocument();
            String message = text == null ? "" : text.replaceAll("\\p{Cc}", " ");
            String old = doc.getText(0, doc.getLength());
            String result = old.substring(0, offset) + message + old.substring(offset+length);
            if (result.codePointCount(0, result.length()) <= DeckersTvStyle.CAPTION_LIMIT)
                super.replace(fb, offset, length, message, attrs);
            else Toolkit.getDefaultToolkit().beep();
        }
    }
}
