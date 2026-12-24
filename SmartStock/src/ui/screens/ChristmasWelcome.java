package ui.screens;

import ui.design.DeckersPalette;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.LocalDate;
import java.time.Month;
import java.util.Random;

/** Seasonal face of the welcome header. The normal header still determines the space it occupies. */
final class ChristmasWelcome extends JPanel {
    static final Color PINE = new Color(0x124837);
    static final Color CRANBERRY = new Color(0x98272a);
    private static final Color GOLD = new Color(0xc4933f);
    private final Icon deckers, smartStock;
    private final Timer snowfall = new Timer(80, e -> repaint());
    private String title = "", subtitle = "";
    private BufferedImage scene;

    static String titleFor(LocalDate day) {
        if (day.getMonth() != Month.DECEMBER || day.getDayOfMonth() > 26) return null;
        return switch (day.getDayOfMonth()) {
            case 24 -> "Happy Christmas Eve!";
            case 26 -> "Happy Boxing Day!";
            default -> "Merry Christmas!";
        };
    }

    ChristmasWelcome(Icon deckers, Icon smartStock) {
        this.deckers = deckers;
        this.smartStock = smartStock;
        setFocusable(false);
        setPreferredSize(new Dimension(0, 0));
        setBackground(new Color(0xfff3df));
        putClientProperty("SmartStock.preserveBackground", Boolean.TRUE);
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                if (isShowing() && scene != null) snowfall.start();
                else snowfall.stop();
            }
        });
        new SwingWorker<BufferedImage, Void>() {
            @Override protected BufferedImage doInBackground() throws IOException {
                try (var in = ChristmasWelcome.class.getResourceAsStream("/Images/welcome-christmas.png")) {
                    return in == null ? null : ImageIO.read(in);
                }
            }

            @Override protected void done() {
                try {
                    scene = get();
                    if (isShowing() && scene != null) snowfall.start();
                    repaint();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException ex) {
                    // Keep the greeting and logos available even if artwork cannot be read.
                    System.getLogger(ChristmasWelcome.class.getName()).log(System.Logger.Level.DEBUG,
                            "Christmas artwork unavailable", ex);
                }
            }
        }.execute();
    }

    void setGreeting(String holiday, String company) {
        title = holiday;
        subtitle = "Welcome to " + company;
        getAccessibleContext().setAccessibleName(title + " " + subtitle);
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            int w = getWidth(), h = getHeight();
            if (w < 1 || h < 1) return;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int edge = Math.min(w / 4, h);
            if (scene != null) {
                // Extend only the blank sky so the tree and snowman retain their proportions.
                int sw = scene.getWidth(), sh = scene.getHeight();
                g.drawImage(scene, 0, 0, edge, h, 0, 0, sh, sh, null);
                g.drawImage(scene, edge, 0, w-edge, h, sh, 0, sw-sh, sh, null);
                g.drawImage(scene, w-edge, 0, w, h, sw-sh, 0, sw, sh, null);
                snow(g, w, h, edge, System.nanoTime() / 1e9);
            }

            int middle = w / 2;
            int available = w - 2 * edge;
            int logoHeight = Math.min(h / 3, available / 6);
            int top = h / 12;
            int deckersWidth = logoWidth(deckers, logoHeight);
            int stockWidth = logoWidth(smartStock, logoHeight);
            int gap = deckersWidth > 0 && stockWidth > 0 ? 36 : 0;
            int x = (w - deckersWidth - stockWidth - gap) / 2;
            drawLogo(g, deckers, x, top, logoHeight);
            if (gap > 0) {
                g.setColor(GOLD);
                int line = x + deckersWidth + gap / 2;
                g.drawLine(line, top + 7, line, top + logoHeight - 7);
            }
            drawLogo(g, smartStock, x + deckersWidth + gap, top, logoHeight);

            centered(g, title, new Font("Georgia", Font.ITALIC, h / 4), PINE, middle, h * 70 / 100, available);
            centered(g, subtitle, new Font(Font.SANS_SERIF, Font.BOLD, h / 10), CRANBERRY,
                    middle, h * 89 / 100, available);
        } finally { g.dispose(); }
    }

    private static int logoWidth(Icon icon, int height) {
        return icon == null || icon.getIconHeight() <= 0 ? 0 : icon.getIconWidth() * height / icon.getIconHeight();
    }

    private void drawLogo(Graphics2D g, Icon icon, int x, int y, int height) {
        if (icon == null || icon.getIconHeight() <= 0) return;
        Graphics2D logo = (Graphics2D) g.create();
        try {
            logo.translate(x, y);
            double scale = (double) height / icon.getIconHeight();
            logo.scale(scale, scale);
            icon.paintIcon(this, logo, 0, 0);
        } finally { logo.dispose(); }
    }

    private static void centered(Graphics2D g, String text, Font font, Color color, int center, int y, int width) {
        int natural = g.getFontMetrics(font).stringWidth(text);
        if (natural > width) font = font.deriveFont(font.getSize2D() * width / natural);
        g.setFont(font);
        g.setColor(color);
        g.drawString(text, center - g.getFontMetrics().stringWidth(text) / 2, y);
    }

    private static void snow(Graphics2D g, int w, int h, int edge, double time) {
        Random flakes = new Random(1225);
        for (int i = 0; i < 82; i++) {
            double depth = flakes.nextDouble();
            double x = flakes.nextDouble() * edge + Math.sin(time * .8 + i) * 6;
            double y = (flakes.nextDouble() * h + time * (8 + 18 * depth)) % (h + 5) - 4;
            double size = 1.2 + depth * 2.7;
            g.setColor(DeckersPalette.withAlpha(Color.WHITE, (int)(90 + depth * 146)));
            g.fill(new Ellipse2D.Double(i % 2 == 0 ? x : w - x, y, size, size));
        }
    }
}
