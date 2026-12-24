package ui.screens;

import ui.design.DeckersPalette;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;

/** The editor and the employee popup render the same card. */
final class GreetingView extends JPanel {
    private final Timer frames = new Timer(40, e -> repaint());
    private final Timer timeout = new Timer(10_000, e -> dismiss());
    private final JRootPane owner;
    private final Component previousGlass;
    private ShiftGreeting greeting;
    private long started;

    GreetingView(JRootPane owner) {
        this.owner = owner;
        previousGlass = owner == null ? null : owner.getGlassPane();
        setOpaque(false);
        timeout.setRepeats(false);
        if (owner != null) {
            setFocusable(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { dismiss(); }
            });
            registerKeyboardAction(e -> dismiss(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), WHEN_IN_FOCUSED_WINDOW);
            registerKeyboardAction(e -> dismiss(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), WHEN_FOCUSED);
        }
    }

    void showCard(ShiftGreeting next) {
        if (owner != null && previousGlass.isVisible()) return;
        greeting = next;
        started = System.nanoTime();
        getAccessibleContext().setAccessibleName(next.description);
        if (owner != null) {
            owner.setGlassPane(this);
            setVisible(true);
            requestFocusInWindow();
        }
        animate();
        repaint();
    }

    private void animate() {
        frames.stop();
        timeout.stop();
        if (greeting == null || !isShowing()) return;
        if (greeting.design.motion() != services.ShiftGreetings.Motion.Still) frames.start();
        if (owner != null) {
            timeout.setInitialDelay(greeting.design.seconds() * 1000);
            timeout.start();
        }
    }

    @Override public void addNotify() {
        super.addNotify();
        animate();
    }

    @Override public void removeNotify() {
        frames.stop();
        timeout.stop();
        super.removeNotify();
    }

    void dismiss() {
        frames.stop();
        timeout.stop();
        greeting = null;
        if (owner != null && owner.getGlassPane() == this) {
            setVisible(false);
            owner.setGlassPane(previousGlass);
        }
        getAccessibleContext().setAccessibleName("");
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (greeting == null) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            int w = getWidth(), h = getHeight();
            double time = (System.nanoTime() - started) / 1e9;
            if (owner != null) {
                g.setColor(DeckersPalette.withAlpha(new Color(0x061623), 182));
                g.fillRect(0, 0, w, h);
                int width = Math.max(1, Math.min(864, Math.min(w - 48, (h - 74) * 3 / 2)));
                int height = width * 2 / 3;
                g.translate((w - width) / 2, (h - height) / 2);
                g.setColor(Color.WHITE);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
                String hint = "Tap anywhere or press Esc to close";
                g.drawString(hint, (width - g.getFontMetrics().stringWidth(hint)) / 2, height + 24);
                w = width;
                h = height;
            }
            greeting.paint(g, w, h, time, owner != null);
        } finally { g.dispose(); }
    }
}
