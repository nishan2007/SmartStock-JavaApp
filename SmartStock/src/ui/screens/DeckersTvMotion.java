package ui.screens;

import services.DeckersTvStyle;
import services.DeckersTvStyle.Transition;
import ui.screens.DeckersTvPoster.Frame;

import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;

import static ui.design.DeckersPalette.*;

/** Time-based wipes between prepared frames. No IO, image decoding or typography on animation ticks. */
final class DeckersTvMotion {
    private DeckersTvMotion() {}

    static int duration(DeckersTvStyle style, Frame next) {
        if (style.transition() == Transition.OFF) return 0;
        return (int)(style.pace().millis() * (next.hero() == null ? 1 : 1.72));
    }

    static void paint(Graphics2D target, int width, int height, Frame old, Frame next,
                      DeckersTvStyle style, int cue, long elapsedMillis) {
        if (width <= 0 || height <= 0) return;
        Transition effect = style.effectAt(cue);
        if (effect == Transition.OFF || elapsedMillis >= duration(style, next)) {
            next.draw(target, 0, 0, width, height, 1);
            return;
        }
        if (old != null && elapsedMillis <= 0) {
            old.draw(target, 0, 0, width, height, 1);
            return;
        }
        double time = Math.max(0,elapsedMillis) / (double)style.pace().millis();
        double t = smooth(time);
        double settle = spring(time/1.72);
        if (old == null || time >= 1) {
            next.draw(target, 0, 0, width, height, settle);
            return;
        }
        Graphics2D g = (Graphics2D)target.create();
        try {
            g.clipRect(0,0,width,height);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            boolean forward = (cue & 1) == 0;
            if (effect == Transition.GLIDE || effect == Transition.LIFT) {
                boolean vertical = effect == Transition.LIFT;
                int full = vertical ? height : width;
                int offset = (int)Math.round((1 - t) * full) * (forward || vertical ? 1 : -1);
                int push = (int)Math.round(-t * full * .19) * (forward || vertical ? 1 : -1);
                old.draw(g, vertical ? 0 : push, vertical ? push : 0, width, height, 1);
                int edge = offset < 0 ? offset + full : offset;
                int shadow = (int)(Math.min(width,height)*.055) * (forward || vertical ? -1 : 1);
                if (shadow != 0) {
                    g.setPaint(new GradientPaint(vertical ? 0 : edge, vertical ? edge : 0, withAlpha(Color.BLACK, 86),
                            vertical ? 0 : edge + shadow, vertical ? edge + shadow : 0, withAlpha(Color.BLACK, 0)));
                    int start = Math.min(edge,edge+shadow);
                    g.fillRect(vertical ? 0 : start, vertical ? start : 0, vertical ? width : Math.abs(shadow),
                            vertical ? Math.abs(shadow) : height);
                }
                next.draw(g,vertical ? 0 : offset,vertical ? offset : 0,width,height,settle);
                return;
            }
            old.draw(g,0,0,width,height,1);
            switch (effect) {
                case DISSOLVE -> {
                    // The arriving poster is already flattened for this effect.
                    g.setComposite(AlphaComposite.SrcOver.derive((float)t));
                }
                case IRIS -> {
                    double cx = width * (forward ? .35 : .65), cy = height*.5;
                    double full = Math.hypot(width*.65, cy);
                    double radius = full*t;
                    g.setColor(withAlpha(YELLOW, 210));
                    double rim = Math.min(width,height)*.018*Math.sin(Math.PI*t);
                    g.fill(new Ellipse2D.Double(cx-radius-rim,cy-radius-rim,2*(radius+rim),2*(radius+rim)));
                    g.clip(new Ellipse2D.Double(cx-radius, cy-radius, 2*radius, 2*radius));
                }
                case SWEEP -> {
                    double slope = height*.28;
                    double band = Math.min(width,height)*.04;
                    double x = (width+slope+3*band)*t - slope - 3*band;
                    g.setColor(ORANGE);
                    g.fill(ribbon(width, height, x+band*2, slope, forward));
                    g.setColor(YELLOW);
                    g.fill(ribbon(width, height, x+band*.75, slope, forward));
                    g.clip(ribbon(width, height, x, slope, forward));
                }
                case BLINDS -> {
                    Path2D pieces = new Path2D.Double();
                    int n = 7;
                    for (int i=0; i<n; i++) {
                        double local = smooth((time - .32*i/(n-1))/.68);
                        int start = (i*width)/n, end = (i+1)*width/n;
                        double size = height*local;
                        pieces.append(new Rectangle2D.Double(start, forward ? 0 : height-size, end-start, size),false);
                    }
                    g.clip(pieces);
                }
                case CURTAIN -> {
                    double span = width*t;
                    g.clip(new Rectangle2D.Double((width-span)/2,0,span,height));
                }
                case BLOOM -> {
                    double w = width*t, h = height*t;
                    double rounding = Math.min(w,h)*1.5*(1-t);
                    g.clip(new RoundRectangle2D.Double((width-w)/2,(height-h)/2,w,h,rounding,rounding));
                }
                default -> {}
            }
            next.draw(g,0,0,width,height,settle);
        } finally {
            g.dispose();
        }
    }

    private static Shape ribbon(double w, double h, double x, double slope, boolean forward) {
        double start = forward ? 0 : w, end = forward ? x : w-x, dx = forward ? slope : -slope;
        Path2D path = new Path2D.Double();
        path.moveTo(start,0);
        path.lineTo(end+dx,0);
        path.curveTo(end+dx*.89,h*.38, end+dx*.17,h*.62, end,h);
        path.lineTo(start,h);
        path.closePath();
        return path;
    }

    private static double smooth(double t) {
        t = Math.max(0,Math.min(1,t));
        return t*t*t*(10+t*(6*t-15));
    }

    private static double spring(double t) {
        double z = Math.min(1,t)-1;
        return 1 + z*z*(2.25*z + 1.25);
    }
}
