package ui.screens;

import services.ShiftGreetings.*;
import ui.design.DeckersLogoManager;
import ui.design.DeckersPalette;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Random;

/** Static artwork is composed once. Only the particles and lights change between frames. */
final class ShiftGreeting {
    private static final int W = 768, H = 512;
    private static final Color IVORY = new Color(0xfff9e9);
    private static final int[][] LIGHTS = {{45,243},{108,58},{153,22},{615,49},{636,33},{752,104},
            {15,164},{69,310},{34,330},{93,404},{558,407},{216,461},{706,116},{79,97}};
    private static final class Artwork {
        static final ImageIcon LOGO = DeckersLogoManager.loadDeckersLogoIcon(ShiftGreeting.class);
        static BufferedImage scene(String path) {
            try (var in = ShiftGreeting.class.getResourceAsStream(path)) {
                return in == null ? null : ImageIO.read(in);
            } catch (IOException ex) { return null; }
        }
    }

    private static final class Winter {
        static final BufferedImage IMAGE = Artwork.scene("/Images/shift-christmas.png");
    }

    private static final class Waterfront {
        static final BufferedImage IMAGE = Artwork.scene("/Images/shift-waterfront.png");
    }

    private static final class Balloons {
        static final BufferedImage IMAGE = Artwork.scene("/Images/shift-balloons.png");
        static final Color[] CONFETTI = {new Color(0xff739b), new Color(0x7ffaff), new Color(0xffda66),
                new Color(0xd7a7ff), IVORY};
        static final int[][] FLAMES = {{353, 384}, {368, 385}, {382, 374}, {400, 384}, {415, 381}};
    }

    private final BufferedImage paper = new BufferedImage(W * 2, H * 2, BufferedImage.TYPE_INT_RGB);
    final Design design;
    final String description;
    private final Color accent;

    static String firstName(String displayName, String username) {
        String name = displayName == null ? "" : displayName.strip();
        if (name.isBlank() || name.equals(username) || name.contains("@")) return "";
        return name.split("\\s+", 2)[0];
    }

    ShiftGreeting(Card card, String name) throws IOException {
        design = card.design();
        accent = new Color(switch (design.accent()) {
            case Gold -> 0xffd582;
            case Rose -> 0xffb6c5;
            case Mint -> 0x96f0cc;
            case Ice -> 0xbce6ff;
        });
        Message message = card.message();
        String heading = message.heading().replaceFirst("[,!.]+$", "");
        description = heading + (name.isBlank() ? "!" : ", " + name + "!") + " "
                + message.body() + " From all of us at Deckers";
        Graphics2D g = paper.createGraphics();
        try {
            g.scale(2, 2);
            quality(g);
            background(g);
            String family = design.type() == Type.Classic ? "Georgia" : Font.SANS_SERIF;
            Font title = new Font(family, design.type() == Type.Classic ? Font.ITALIC : Font.BOLD, 54);
            boolean balloons = design.background() == Background.Balloons;
            star(g, W / 2, balloons ? 30 : 51, 13, accent);
            if (balloons) g.translate(0, -36);
            int titleWidth = balloons || design.motion() == Motion.Fireworks ? 468 : 535;
            centered(g, heading + (name.isBlank() ? "!" : ","), title, IVORY, name.isBlank() ? 160 : 126, titleWidth);
            if (!name.isBlank()) centered(g, name + "!", title.deriveFont(62f), accent, 191, Math.min(titleWidth, 510));
            g.setColor(accent);
            g.drawLine(302, 217, 372, 217);
            g.drawLine(396, 217, 466, 217);
            star(g, W / 2, 217, 6, accent);
            body(g, message.body());
            if (balloons) g.translate(0, -10);
            centered(g, "F R O M   A L L   O F   U S   A T", new Font(Font.SANS_SERIF, Font.BOLD, 11),
                    accent, 326, 340);
            if (Artwork.LOGO != null && Artwork.LOGO.getIconWidth() > 0) {
                Image logo = DeckersLogoManager.scaleToFit(Artwork.LOGO.getImage(), 334, 112);
                g.drawImage(logo, (W - logo.getWidth(null) / 2) / 2, 337,
                        logo.getWidth(null) / 2, logo.getHeight(null) / 2, null);
            } else centered(g, "Deckers", title.deriveFont(42f), IVORY, 378, 300);
        } finally { g.dispose(); }
    }

    private void background(Graphics2D g) throws IOException {
        Color base = switch (design.background()) {
            case Evergreen -> new Color(0x125448);
            case Plum -> DeckersPalette.PURPLE;
            default -> new Color(0x10305a);
        };
        g.setPaint(new GradientPaint(0, 0, base, W, H, new Color(0x08172a)));
        g.fillRect(0, 0, W, H);
        BufferedImage scene = switch (design.background()) {
            case Balloons -> Balloons.IMAGE;
            case Christmas -> Winter.IMAGE;
            case Waterfront -> Waterfront.IMAGE;
            default -> null;
        };
        if (scene != null) {
            g.drawImage(scene, 0, 0, W, H, null);
        } else if (design.background() == Background.Custom) {
            var custom = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(design.image())));
            g.drawImage(custom, 0, 0, W, H, null);
            g.setPaint(new RadialGradientPaint(W / 2f, H / 2f, 440, new float[]{0, .55f, 1},
                    new Color[]{new Color(0, 9, 23, 205), new Color(0, 9, 23, 177), new Color(0, 9, 23, 48)}));
            g.fillRect(0, 0, W, H);
        } else {
            g.setColor(DeckersPalette.withAlpha(accent, 130));
            g.drawRoundRect(18, 18, W-36, H-36, 19, 19);
            g.drawRoundRect(23, 23, W-46, H-46, 15, 15);
            for (int x : new int[]{65, W-65}) for (int y : new int[]{65, H-65}) {
                star(g, x, y, 16, accent);
                star(g, x + 18, y - 12, 4, IVORY);
                star(g, x - 18, y + 11, 6, IVORY);
            }
        }
    }

    private static void quality(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    private static void centered(Graphics2D g, String text, Font font, Color color, int y, int width) {
        int natural = g.getFontMetrics(font).stringWidth(text);
        if (natural > width) font = font.deriveFont(font.getSize2D() * width / natural);
        g.setFont(font);
        g.setColor(color);
        g.drawString(text, (W - g.getFontMetrics().stringWidth(text)) / 2, y);
    }

    private static void body(Graphics2D g, String text) {
        Font font = new Font(Font.SANS_SERIF, Font.PLAIN, 19);
        List<String> lines = new ArrayList<>();
        for (int size = 19; size >= 12; size--) {
            font = font.deriveFont((float) size);
            FontMetrics fm = g.getFontMetrics(font);
            lines.clear();
            String line = "";
            for (String word : text.strip().split("\\s+")) {
                String next = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && fm.stringWidth(next) > 498) {
                    lines.add(line);
                    line = word;
                } else line = next;
            }
            lines.add(line);
            if (lines.size() <= 3) break;
        }
        int step = lines.size() > 2 ? 22 : 27;
        int y = 270 - (lines.size() - 1) * step / 2;
        for (String line : lines) {
            centered(g, line, font, IVORY, y, 500);
            y += step;
        }
    }

    private static void star(Graphics2D g, int x, int y, int r, Color color) {
        g.setColor(color);
        int a = Math.max(1, r / 5);
        g.fillPolygon(new int[]{x,x+a,x+r,x+a,x,x-a,x-r,x-a}, new int[]{y-r,y-a,y,y+a,y+r,y+a,y,y-a}, 8);
    }

    void paint(Graphics2D graphics, int width, int height, double time, boolean popup) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            quality(g);
            double scale = Math.min(width / (double) W, height / (double) H);
            if (popup && design.motion() != Motion.Still) {
                double progress = Math.min(1, time / .38);
                scale *= 1 - .12 * Math.pow(1 - progress, 3);
            }
            g.translate((width - W * scale) / 2, (height - H * scale) / 2);
            g.scale(scale, scale);
            g.clip(new RoundRectangle2D.Double(0, 0, W, H, 24, 24));
            g.drawImage(paper, 0, 0, W, H, null);
            if (design.motion() == Motion.Fireworks) fireworks(g, time);
            else if (design.motion() != Motion.Still) particles(g, time);
            if (design.background() == Background.Balloons && design.motion() != Motion.Still) {
                for (int[] flame : Balloons.FLAMES) {
                    double glow = .55 + .25 * Math.sin(time * 7 + flame[0]) + .2 * Math.cos(time * 13 + flame[1]);
                    g.setPaint(new RadialGradientPaint(flame[0], flame[1], 22, new float[]{0, 1},
                            new Color[]{new Color(255, 210, 90, (int)(145 * glow)), new Color(255, 148, 20, 0)}));
                    g.fillOval(flame[0] - 22, flame[1] - 22, 44, 44);
                }
            }
        } finally { g.dispose(); }
    }

    private record Burst(int x, int y, int radius, double offset, Color color) {}
    private static final Burst[] SHOW = {
            new Burst(69, 153, 68, 1.16, new Color(0xffbf55)),
            new Burst(700, 122, 65, 0.96, new Color(0xff789d)),
            new Burst(88, 57, 46, 0.08, new Color(0x63eaff)),
            new Burst(705, 233, 63, 0.37, new Color(0xffc464)),
            new Burst(59, 259, 53, 2.33, new Color(0xff82bc)),
            new Burst(678, 45, 36, 2.1, new Color(0x6fffe5))
    };

    private static void fireworks(Graphics2D g, double time) {
        g.setStroke(new BasicStroke(1.25f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (Burst burst : SHOW) {
            double t = (time + burst.offset) % 3.45 - .88;
            if (t < 0) {
                // Slow the rising comet as it reaches the burst point.
                double u = -t / .88;
                int y = burst.y + (int)((390 - burst.y) * u * u);
                int x = burst.x + (int)((burst.x < W / 2 ? 34 : -34) * u);
                int tail = (int)(14 + 60 * u);
                g.setPaint(new GradientPaint(x, y, IVORY, x, y + tail, DeckersPalette.withAlpha(burst.color, 0)));
                g.drawLine(x, y, x + (burst.x < W / 2 ? 4 : -4), y + tail);
                star(g, x, y, 4, IVORY);
                continue;
            }
            if (t >= 1.9) continue;
            // Each spark keeps its initial velocity as the render frame rate changes.
            Random sparks = new Random(burst.x);
            double travel = 1 - Math.exp(-2.5 * t);
            double inner = Math.max(0, travel - .82 * Math.exp(-1.55 * t));
            double drop = 16 * t * t;
            int glow = (int)(185 * Math.exp(-3 * t));
            g.setPaint(new RadialGradientPaint(burst.x, burst.y, burst.radius, new float[]{0, 1},
                    new Color[]{DeckersPalette.withAlpha(burst.color, glow), DeckersPalette.withAlpha(burst.color, 0)}));
            g.fillOval(burst.x - burst.radius, burst.y - burst.radius, burst.radius * 2, burst.radius * 2);
            for (int j = 0; j < 80; j++) {
                double angle = (j + sparks.nextDouble() * .7) * Math.PI / 40;
                double speed = burst.radius * (.55 + sparks.nextDouble() * .45) * (j % 3 == 0 ? .62 : 1);
                double dx = speed * Math.cos(angle), dy = speed * Math.sin(angle);
                double life = 1.1 + sparks.nextDouble() * .8;
                if (t >= life) continue;
                int alpha = (int)(255 * Math.min(1, (life - t) * 1.3));
                double x = burst.x + dx * travel, y = burst.y + dy * travel + drop;
                double tx = burst.x + dx * inner, ty = burst.y + dy * inner + drop * .84;
                g.setColor(DeckersPalette.withAlpha(burst.color, alpha / 3));
                g.draw(new Line2D.Double(tx, ty, x, y));
                g.setColor(DeckersPalette.withAlpha(burst.color, alpha));
                g.draw(new Line2D.Double((x + tx) / 2, (y + ty) / 2, x, y));
                if (Math.sin(t * 14 + j) > .35)
                    star(g, (int)x, (int)y, j % 6 == 0 ? 3 : 1, DeckersPalette.withAlpha(IVORY, alpha));
            }
        }
    }

    private void particles(Graphics2D g, double time) {
        Random random = new Random(2412);
        boolean confetti = design.motion() == Motion.Confetti;
        for (int i = 0; i < 124; i++) {
            double phase = random.nextDouble() * 6.28;
            double depth = random.nextDouble();
            double x = random.nextDouble() * W;
            double y = random.nextDouble() * H;
            if (design.motion() == Motion.Sparkle) {
                if (x < 120 || x > W - 120 || y < 65 || y > 410)
                    star(g, (int)x, (int)y, 1 + i % 5, DeckersPalette.withAlpha(accent, (int)(125 + 110 * Math.sin(time*2 + phase))));
                continue;
            }
            x += Math.sin(phase + time * .9) * (8 + 13 * depth);
            y = (y + time * (15 + depth * 32) * (confetti ? 2 : 1)) % (H + 16) - 8;
            double fade = Math.min(1, Math.max(.07, Math.max((Math.abs(x-384)-210)/80, (Math.abs(y-225)-155)/66)));
            int alpha = (int) (fade * (90 + 140 * depth));
            if (confetti && design.background() == Background.Balloons) {
                if (x > 135 && x < W - 135 && y > 46 && y < 350) continue;
                g.setColor(DeckersPalette.withAlpha(Balloons.CONFETTI[i % Balloons.CONFETTI.length], alpha));
                double angle = time * (2 + depth) + phase;
                AffineTransform original = g.getTransform();
                g.rotate(angle, x, y);
                g.fillRoundRect((int)x, (int)y, 2 + (int)(3 * Math.abs(Math.sin(angle * 2))), 8, 2, 2);
                g.setTransform(original);
            } else if (confetti) {
                g.setColor(DeckersPalette.withAlpha(i % 3 == 0 ? DeckersPalette.CORAL : i % 3 == 1 ? accent : IVORY, alpha));
                g.fillRoundRect((int)x, (int)y, 4, (int)(2 + 7 * Math.abs(Math.sin(time * 4 + phase))), 2, 2);
            } else {
                g.setColor(DeckersPalette.withAlpha(Color.WHITE, alpha));
                g.fill(new Ellipse2D.Double(x, y, 1 + 3 * depth, 1 + 3 * depth));
            }
        }
        if (design.background() == Background.Christmas) {
            for (int i = 0; i < LIGHTS.length; i++) {
                int x = LIGHTS[i][0], y = LIGHTS[i][1];
                double glow = Math.pow(.5 + .5 * Math.sin(i * 2.3 + time * 2.7), 3);
                g.setPaint(new RadialGradientPaint(x, y, 18, new float[]{0, 1},
                        new Color[]{DeckersPalette.withAlpha(accent, (int)(150 * glow)), DeckersPalette.withAlpha(accent, 0)}));
                g.fillOval(x - 18, y - 18, 36, 36);
                star(g, x, y, (int)(3 + 9 * glow), DeckersPalette.withAlpha(IVORY, (int)(245 * glow)));
            }
        }
    }
}
