package ui.screens;

import services.DeckersTvStyle;
import services.DeckersTvStyle.Design;
import services.LanApiClient.TvAd;
import ui.design.DeckersLogoManager;
import utils.CurrencyFormatter;

import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.util.Locale;

import static ui.design.DeckersPalette.*;
import static ui.screens.DeckersTvArt.*;
import static ui.screens.DeckersTvType.*;

/** A resolution-independent composition. Artwork supplied by the store is always shown intact. */
final class DeckersTvPoster {
    private DeckersTvPoster() {}

    /** The photo and its mount can settle into place without moving the type or resampling approved art. */
    record Frame(BufferedImage base, BufferedImage hero, int x, int y) {
        void draw(Graphics2D g, int left, int top, int width, int height, double settle) {
            g.drawImage(base, left, top, width, height, null);
            if (hero == null) return;
            double sx = width / (double)base.getWidth();
            double sy = height / (double)base.getHeight();
            int w = (int)Math.round(hero.getWidth()*sx);
            int h = (int)Math.round(hero.getHeight()*sy);
            int dx = left + (int)Math.round(x*sx);
            int dy = top + (int)Math.round(y*sy);
            double zoom = 1 - .055 * (1 - settle);
            double floatUp = .044 * height * (1 - settle);
            int targetW = (int)Math.round(w * zoom), targetH = (int)Math.round(h * zoom);
            g.drawImage(hero, dx + (w-targetW)/2, dy + (h-targetH)/2 + (int)Math.round(floatUp),
                    targetW, targetH, null);
        }
    }

    private static final class Layer {
        BufferedImage image;
        int x, y;
    }

    private static class Brand {
        static final Image LOGO = logo();
        private static Image logo() {
            var icon = DeckersLogoManager.loadDeckersLogoIcon(DeckersTvPoster.class);
            return icon == null ? null : DeckersLogoManager.scaleToFit(icon.getImage(), 630, 210);
        }
    }

    static Frame prepare(int width, int height, TvAd product, BufferedImage photo,
                         DeckersTvStyle style, int cue, String idleText, boolean separateHero) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Layer layer = new Layer();
        Graphics2D g = image.createGraphics();
        try {
            // A dissolve needs a flattened frame so that the photo and its background fade together.
            boolean animatePhoto = separateHero && style.effectAt(cue) != DeckersTvStyle.Transition.DISSOLVE
                    && style.transition() != DeckersTvStyle.Transition.OFF;
            paint(g, width, height, product, photo, style, cue, idleText, animatePhoto ? layer : null);
        } finally {
            g.dispose();
        }
        return new Frame(image, layer.image, layer.x, layer.y);
    }

    static BufferedImage render(int width, int height, TvAd product, BufferedImage photo,
                                DeckersTvStyle style, int cue, String idleText) {
        return prepare(width,height,product,photo,style,cue,idleText,false).base();
    }

    private static void paint(Graphics2D g, int width, int height, TvAd product, BufferedImage photo,
                              DeckersTvStyle style, int cue, String idleText, Layer heroLayer) {
        if (width < 1 || height < 1) return;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        if (product != null && product.artwork() != null && photo != null) {
            g.setColor(Color.BLACK);
            g.fillRect(0,0,width,height);
            DeckersTvSlide.paintArtwork(g, photo, width, height);
            return;
        }
        double scale = Math.min(width, height) / 1000.0;
        double w = Math.min(2400, width / scale), h = Math.min(2300, height / scale);
        Design design = product == null ? Design.ORBIT : style.lookAt(cue);
        Palette colors = palette(design);
        g.setColor(colors.base());
        g.fillRect(0,0,width,height);
        g.translate((width - w*scale) / 2, (height - h*scale) / 2);
        g.scale(scale,scale);
        if (product == null || product.artwork() != null) {
            background(g, Design.ORBIT, w, h, w*.5, h*.5, Math.min(w,h)*.45);
            double logo = Math.min(795, w*.65);
            logo(g, (w-logo)/2, h*.45 - logo/6, logo);
            line(g, idleText == null ? "" : idleText, BODY, 56, .01f, Color.WHITE, w*.1,
                    h*.45+logo/6+84,w*.8,true);
            return;
        }
        boolean hero = photo != null;
        boolean stack = w < h * 1.24;
        boolean left = design == Design.CITRUS || design == Design.TIDE || design == Design.MIDNIGHT;
        double margin = Math.min(w*.061, 125);
        double logoWidth = stack ? Math.min(302, h*.21) : Math.min(303, w*.165);
        double x = hero && !stack && left ? w*.54 : margin;
        double textWidth = hero && !stack ? w*.46 - margin : w - 2*margin;
        double logoY = stack ? Math.min(68, h*.045) : 77;
        double mx = hero ? (stack ? w*.50 : w*(left ? .256 : .744)) : w*1.14;
        double my = hero ? (stack ? h*.33 : h*.50) : h*.06;
        double photoWidth = stack ? w*.78 : Math.min(w*.435, 990);
        double photoHeight = stack ? Math.min(h*.38, 860) : h*.755;
        double radius = hero ? (stack ? Math.min(w*.42,h*.176) : Math.min(w*.22,520)) : w*.275;
        background(g, design, w, h, mx, my, radius);
        if (hero && heroLayer != null) {
            int layerW = stack ? width : (int)Math.ceil(width*.55);
            int layerH = stack ? (int)Math.ceil(height*.63) : height;
            heroLayer.x = stack || left ? 0 : width-layerW;
            heroLayer.image = new BufferedImage(layerW, layerH, BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D floating = heroLayer.image.createGraphics();
            try {
                floating.setRenderingHints(g.getRenderingHints());
                floating.translate(-heroLayer.x, 0);
                floating.transform(g.getTransform());
                frame(floating, design, photo, mx, my, photoWidth, photoHeight);
            } finally {
                floating.dispose();
            }
        } else if (hero) {
            frame(g, design, photo, mx, my, photoWidth, photoHeight);
        } else {
            glint(g, w*.912, h*.84, 59, colors.accent());
            glint(g, w*.853, h*.875, 27, colors.price());
        }
        logo(g, x, logoY, logoWidth);
        String caption = style.caption().toUpperCase(Locale.ROOT);
        boolean headerCaption = stack || !hero;
        if (headerCaption && !caption.isBlank()) {
            double start = x+logoWidth+52;
            line(g, caption, BODY, 35, .065f, colors.text(), start, logoY+logoWidth/6,
                    Math.max(1, w-margin-start), false);
        }
        double top = !hero ? logoY + logoWidth/3 + 62 : stack ? h*.555 : logoY + logoWidth/3 + 54;
        double bottom = h - (stack ? Math.min(h*.072, 125) : 105);
        double available = bottom-top;
        boolean center = stack && hero;
        if (!hero) textWidth *= .86;
        String variants = detail(product);
        double gap = Math.min(42, available*.058);
        double priceSize = style.hidePrice() ? 0 : Math.min(204, available*.29);
        double priceArea = style.hidePrice() ? 0 : priceSize*(design == Design.CITRUS ? 1.24 : 1.04);
        double detailSize = variants.isEmpty() ? 0 : Math.min(46, available*.08);
        double detailArea = detailSize == 0 ? 0 : detailSize + gap*.92;
        double captionArea = caption.isBlank() || headerCaption ? 0 : 70;
        double titleArea = available - priceArea - detailArea - captionArea - (priceArea > 0 ? gap*1.54 : 0);
        double titleSize = Math.min(hero ? 135 : 198, Math.min(textWidth*.22, titleArea*.77));
        var title = headline(g, product.name(), textWidth, titleArea, titleSize);
        double y = top + (titleArea-title.height()) * .49;
        if (captionArea > 0) {
            g.setColor(design == Design.CITRUS ? INK : colors.accent());
            g.fill(new RoundRectangle2D.Double(x, y+12, 55, 8, 8, 8));
            line(g, caption, DISPLAY, 32, .07f, colors.secondary(), x+74, y+16, textWidth-74, false);
            y += captionArea;
        }
        title.paint(g, colors.text(), x, y, textWidth, center);
        y += title.height();
        if (detailArea > 0) {
            line(g, variants, DISPLAY, detailSize, .01f, colors.secondary(), x, y+gap*.92+detailSize*.5,
                    textWidth, center);
            y += detailArea;
        }
        if (!style.hidePrice()) {
            double cy = y + gap*1.54 + priceArea*.5;
            price(g, design, CurrencyFormatter.format(product.price()), priceSize, colors, x, cy, textWidth, center);
        }
    }

    static void logo(Graphics2D g, double x, double y, double width) {
        if (Brand.LOGO == null) {
            line(g,"DECKERS",DISPLAY,width/5,.04f,ORANGE,x,y+width/6,width,false);
            return;
        }
        double height = width * Brand.LOGO.getHeight(null) / Brand.LOGO.getWidth(null);
        g.drawImage(Brand.LOGO, (int)x, (int)y, (int)width, (int)height, null);
    }

    private static void price(Graphics2D g, Design design, String price, double size,
                              Palette colors, double x, double y, double width, boolean center) {
        if (design == Design.CITRUS) {
            double pad = size*.33;
            double actual = face(DISPLAY, price, size, -.045f).getStringBounds(price,g.getFontRenderContext()).getWidth();
            double tagWidth = Math.min(width, actual + pad*2);
            double tagHeight = size*1.24;
            if (center) x += (width - tagWidth)/2;
            var tag = new Area(new RoundRectangle2D.Double(x, y-tagHeight/2, tagWidth, tagHeight, 28, 28));
            for (double edge : new double[]{x,x+tagWidth}) {
                tag.subtract(new Area(new Ellipse2D.Double(edge - 16, y-16, 32,32)));
            }
            g.setColor(INK);
            g.fill(tag);
            line(g, price, DISPLAY, size, -.045f, colors.price(), x+pad, y-2, tagWidth-2*pad,true);
            return;
        }
        double amountWidth = line(g, price, DISPLAY, size, -.04f, colors.price(), x, y, width, center);
        double start = center ? x + (width-amountWidth)/2 : x;
        if (design == Design.POP) {
            double base = y + size*.52;
            g.setColor(CORAL);
            g.setStroke(new BasicStroke((float)(size*.06), BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
            g.draw(new QuadCurve2D.Double(start,base,start+amountWidth*.36,base-size*.09,start+amountWidth,base));
        }
        if (design == Design.GALLERY) {
            g.setColor(withAlpha(PURPLE, 94));
            g.setStroke(new BasicStroke(2));
            g.draw(new Line2D.Double(x,y-size*.62,x+width,y-size*.62));
        }
    }

    private static void frame(Graphics2D source, Design design, BufferedImage image, double cx, double cy,
                              double maxWidth, double maxHeight) {
        double aspect = (double) image.getWidth()/image.getHeight();
        double mat = Math.max(.78, Math.min(1.43, aspect));
        double w = Math.min(maxWidth, maxHeight * mat), h = w/mat;
        double border = switch (design) {
            case GALLERY, MIDNIGHT -> 0;
            case CITRUS -> 29;
            default -> 14;
        };
        double angle = switch (design) {
            case ORBIT -> 3.6;
            case CITRUS -> -5.5;
            case POP -> 3;
            default -> 0;
        };
        double rounding = switch (design) {
            case CITRUS, MIDNIGHT -> 5;
            case POP -> 55;
            case TIDE -> 156;
            default -> 86;
        };
        Graphics2D g = (Graphics2D)source.create();
        try {
            g.translate(cx,cy);
            g.rotate(Math.toRadians(angle));
            Shape paper = new RoundRectangle2D.Double(-w/2,-h/2,w,h,rounding,rounding);
            if (design == Design.POP) {
                g.setColor(INK);
                g.fill(AffineTransform.getTranslateInstance(18,20).createTransformedShape(paper));
            } else {
                for (int i=26;i>0;i-=2) {
                    g.setColor(withAlpha(INK, 5));
                    g.fill(new RoundRectangle2D.Double(-w/2-i*.65,-h/2-i*.7+24,w+i*1.3,h+i*1.6,
                            rounding+i,rounding+i));
                }
            }
            g.setColor(Color.WHITE);
            g.fill(paper);
            double usableW = w-border*2, usableH = h-border*2;
            double ratio = Math.min(usableW/image.getWidth(),usableH/image.getHeight());
            int picW = (int)Math.round(image.getWidth()*ratio), picH = (int)Math.round(image.getHeight()*ratio);
            var old = g.getClip();
            double trim = Math.max(1,rounding-2*border);
            g.clip(new RoundRectangle2D.Double(-usableW/2,-usableH/2,usableW,usableH,trim,trim));
            g.drawImage(image, -picW/2, -picH/2, picW, picH, null);
            g.setClip(old);
            if (design == Design.POP) {
                g.setStroke(new BasicStroke(8));
                g.setColor(INK);
                g.draw(paper);
            }
            switch (design) {
                case CITRUS -> {
                    g.rotate(.12, 0, -h/2);
                    g.setColor(withAlpha(Color.WHITE,191));
                    g.fill(new Rectangle2D.Double(-99,-h/2-21,198,48));
                }
                case ORBIT, MIX -> {
                    glint(g,-w*.45,h*.46,72,YELLOW);
                    glint(g,-w*.35,h*.55,26,Color.WHITE);
                    glint(g,w*.43,-h*.5,48,Color.WHITE);
                }
                case GALLERY -> burst(g,w*.435,-h*.485,56,ORANGE);
                case TIDE -> {
                    glint(g,w*.44,h*.43,69,YELLOW);
                    glint(g,w*.34,h*.50,23,TEAL);
                }
                case POP -> strokes(g,w*.435,-h*.46,INK);
                case MIDNIGHT -> {
                    g.setColor(Color.WHITE);
                    for (int i=0;i<5;i++) {
                        double px = -w*.45+i*25;
                        var stripe = new Path2D.Double();
                        stripe.moveTo(px,h/2+41);
                        stripe.lineTo(px+24,h/2-14);
                        stripe.lineTo(px+38,h/2-14);
                        stripe.lineTo(px+14,h/2+41);
                        stripe.closePath();
                        g.fill(stripe);
                    }
                }
            }
        } finally { g.dispose(); }
    }
}
