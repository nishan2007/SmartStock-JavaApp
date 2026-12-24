package ui.screens;

import services.DeckersTvStyle.Design;

import java.awt.*;
import java.awt.geom.*;

import static ui.design.DeckersPalette.*;

/** Decorative print elements used by the TV and its style swatches. */
final class DeckersTvArt {
    private DeckersTvArt() {}

    static final Color INK = new Color(28, 16, 59);
    static final Color PAPER = new Color(255, 250, 239);
    static final Color TEAL = new Color(0, 82, 77);
    static final Color MINT = new Color(150, 255, 217);
    static final Color LILAC = new Color(220, 203, 255);
    static final Color PINK = new Color(255, 188, 211);
    static final Color GOLD = blend(YELLOW, ORANGE, .28);

    record Palette(Color base, Color text, Color secondary, Color price, Color accent) {}

    static Palette palette(Design design) {
        return switch (design) {
            case ORBIT, MIX -> new Palette(blend(INK, PURPLE, .76), Color.WHITE, LILAC, YELLOW, MAGENTA);
            case CITRUS -> new Palette(GOLD, INK, INK, Color.WHITE, ORANGE);
            case GALLERY -> new Palette(PAPER, INK, blend(INK, Color.WHITE, .26), PURPLE, ORANGE);
            case TIDE -> new Palette(TEAL, Color.WHITE, MINT, YELLOW, MINT);
            case POP -> new Palette(PINK, INK, INK, INK, CORAL);
            case MIDNIGHT -> new Palette(INK, Color.WHITE, LILAC, blend(ORANGE, YELLOW, .28), ORANGE);
        };
    }

    static void background(Graphics2D g, Design design, double w, double h, double cx, double cy, double radius) {
        Color base = palette(design).base();
        g.setColor(base);
        g.fill(new Rectangle2D.Double(0, 0, w, h));
        switch (design) {
            case ORBIT, MIX -> {
                g.setPaint(new RadialGradientPaint((float)cx, (float)cy, (float)Math.max(w,h),
                        new float[]{0, .38f, 1}, new Color[]{new Color(149, 46, 210), base, INK}));
                g.fill(new Rectangle2D.Double(0, 0, w, h));
                oval(g, cx, cy, radius * 2.3, radius * 2.3, withAlpha(MAGENTA, 51));
                ring(g, cx, cy, radius * 2.64, radius * 1.59, -32, withAlpha(LILAC, 150), 4);
                ring(g, cx, cy, radius * 2.85, radius * 1.75, -32, withAlpha(LILAC, 80), 3);
                ring(g, cx, cy, radius * 3.02, radius * 1.89, -32, withAlpha(LILAC, 40), 3);
            }
            case CITRUS -> {
                g.setPaint(new GradientPaint(0, 0, blend(YELLOW, Color.WHITE, .35), (float)w, (float)h, GOLD));
                g.fill(new Rectangle2D.Double(0, 0, w, h));
                double extent = 2 * Math.max(w,h);
                g.setColor(withAlpha(ORANGE, 50));
                for (int i = 0; i < 24; i++) {
                    double a = Math.toRadians(i * 15 + 4);
                    var ray = new Path2D.Double();
                    ray.moveTo(cx, cy);
                    ray.lineTo(cx + Math.cos(a) * extent, cy + Math.sin(a) * extent);
                    ray.lineTo(cx + Math.cos(a + .112) * extent, cy + Math.sin(a + .112) * extent);
                    ray.closePath();
                    g.fill(ray);
                }
                oval(g, cx, cy, radius * 2.28, radius * 2.28, ORANGE);
            }
            case GALLERY -> {
                double r = radius * 1.08;
                oval(g, cx, cy, r * 2, r * 2, blend(PURPLE, PAPER, .84));
                ring(g, cx, cy, r * 2 + 44, r * 2 + 44, 0, withAlpha(PURPLE, 95), 2);
                g.setColor(ORANGE);
                g.fill(new Rectangle2D.Double(0, 0, w, 17));
            }
            case TIDE -> {
                g.setPaint(new GradientPaint(0, 0, TEAL.brighter(), (float)w, (float)h, blend(TEAL, INK, .53)));
                g.fill(new Rectangle2D.Double(0, 0, w, h));
                oval(g, cx, cy, radius * 2.22, radius * 2.22, MINT);
                for (int i = 0; i < 8; i++) {
                    double y = h - 24 - 11 * i;
                    var wave = new Path2D.Double();
                    wave.moveTo(0, y);
                    wave.curveTo(w*.27, y - 180, w*.64, y + 135, w, y - 14);
                    g.setColor(withAlpha(MINT, 154 - i * 15));
                    g.setStroke(new BasicStroke(3));
                    g.draw(wave);
                }
            }
            case POP -> {
                g.setColor(blend(PINK, PAPER, .45));
                var blob = new Path2D.Double();
                blob.moveTo(0, h*.13);
                blob.curveTo(w*.18, h*.7, w*.68, -h*.17, w, h*.54);
                blob.lineTo(w, h);
                blob.lineTo(0, h);
                blob.closePath();
                g.fill(blob);
                oval(g, cx, cy, radius * 2.26, radius * 2.26, blend(LILAC, PURPLE, .10));
                for (int i = 0; i < 14; i++) for (int j = 0; j < 10; j++) {
                    double width = 3 + (i+j)%3;
                    oval(g, cx + radius*.70 + i*23, cy - radius*1.08 + j*19,
                            width * 2, width * 2, withAlpha(INK, 170));
                }
            }
            case MIDNIGHT -> {
                g.setPaint(new GradientPaint(0, (float)h, new Color(13, 13, 32), (float)w, 0, INK));
                g.fill(new Rectangle2D.Double(0, 0, w, h));
                var cut = g.create();
                try {
                    Graphics2D p = (Graphics2D)cut;
                    p.rotate(-.22, cx, cy);
                    p.setColor(ORANGE);
                    p.fill(new Rectangle2D.Double(cx - radius*.82, cy - radius, radius*1.64, radius*2));
                    p.setStroke(new BasicStroke(3));
                    for (int i = 0; i < 9; i++) {
                        double d = radius*.023 * (i+1);
                        p.setColor(withAlpha(ORANGE, 180 - i*18));
                        p.draw(new Rectangle2D.Double(cx - radius*.82 - d, cy - radius - d,
                                radius*1.64 + 2*d, radius*2 + 2*d));
                    }
                } finally { cut.dispose(); }
            }
        }
    }

    static void ring(Graphics2D g, double cx, double cy, double w, double h, double angle, Color ink, float thickness) {
        var ellipse = new Ellipse2D.Double(cx - w/2, cy - h/2, w, h);
        g.setStroke(new BasicStroke(thickness));
        g.setColor(ink);
        g.draw(AffineTransform.getRotateInstance(Math.toRadians(angle), cx, cy).createTransformedShape(ellipse));
    }

    static void oval(Graphics2D g, double cx, double cy, double w, double h, Color color) {
        g.setColor(color);
        g.fill(new Ellipse2D.Double(cx-w/2, cy-h/2, w, h));
    }

    static void glint(Graphics2D g, double cx, double cy, double r, Color color) {
        var path = new Path2D.Double();
        path.moveTo(cx,cy-r);
        path.curveTo(cx+r*.12,cy-r*.22,cx+r*.2,cy-r*.12,cx+r,cy);
        path.curveTo(cx+r*.2,cy+r*.12,cx+r*.12,cy+r*.22,cx,cy+r);
        path.curveTo(cx-r*.12,cy+r*.22,cx-r*.2,cy+r*.12,cx-r,cy);
        path.curveTo(cx-r*.2,cy-r*.12,cx-r*.12,cy-r*.22,cx,cy-r);
        g.setColor(color);
        g.fill(path);
    }

    static void burst(Graphics2D g, double cx, double cy, double r, Color color) {
        var star = new Path2D.Double();
        for (int i=0; i<24; i++) {
            double theta = Math.PI*i/12;
            double len = i%2==0 ? r : .66*r;
            double x = cx + Math.cos(theta)*len, y = cy + Math.sin(theta)*len;
            if (i==0) star.moveTo(x,y); else star.lineTo(x,y);
        }
        star.closePath();
        g.setColor(color);
        g.fill(star);
    }

    static void strokes(Graphics2D g, double x, double y, Color color) {
        g.setColor(color);
        g.setStroke(new BasicStroke(11, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 0; i < 3; i++) {
            double angle = (i - 1) * .49 - Math.PI / 4;
            double end = i==1 ? 103 : 82;
            g.draw(new Line2D.Double(x+Math.cos(angle)*32, y+Math.sin(angle)*32,
                    x+Math.cos(angle)*end, y+Math.sin(angle)*end));
        }
    }
}
