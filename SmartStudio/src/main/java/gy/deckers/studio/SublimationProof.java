package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationRenderer;
import publishing.SublimationSurface;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Map;

/** Maps the right-reading artwork onto a photographed blank. */
final class SublimationProof {
    private static final int ARTWORK_EDGE = 1600;

    static BufferedImage render(Publication document, int page, Map<String, String> fields,
                                SublimationSurface.View view) throws IOException {
        BufferedImage blank;
        try (var input = document.openAsset(view.asset())) { blank = ImageIO.read(input); }
        if (blank == null) throw new IOException("The product proof photo is unreadable.");
        var artwork = artwork(document, page, fields, ARTWORK_EDGE, false);
        int artworkWidth = artwork.getWidth(), artworkHeight = artwork.getHeight();

        int width = blank.getWidth(), height = blank.getHeight();
        var mapped = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D projection = mapped.createGraphics();
        try {
            projection.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            projection.clip(AffineTransform.getScaleInstance(width, height)
                    .createTransformedShape(SublimationSurface.path(view.mask())));
            int segments = view.top().size() - 1;
            for (int i = 0; i < segments; i++) {
                double left = (view.from() + (view.to() - view.from()) * i / segments) * artworkWidth;
                double right = (view.from() + (view.to() - view.from()) * (i + 1) / segments) * artworkWidth;
                Point2D a = pixel(view.top().get(i), width, height);
                Point2D b = pixel(view.top().get(i + 1), width, height);
                Point2D c = pixel(view.bottom().get(i), width, height);
                Point2D d = pixel(view.bottom().get(i + 1), width, height);
                triangle(projection, artwork, a, b, c, a, b, c, left, right, artworkHeight, view.to() > 1);
                Point2D virtualTopLeft = new Point2D.Double(b.getX() + c.getX() - d.getX(), b.getY() + c.getY() - d.getY());
                triangle(projection, artwork, b, d, c, virtualTopLeft, b, c, left, right, artworkHeight, view.to() > 1);
            }
        } finally {
            projection.dispose();
        }

        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int photo = blank.getRGB(x, y);
                int ink = mapped.getRGB(x, y);
                result.setRGB(x, y, (ink >>> 24) == 0 ? photo : blend(photo, ink));
            }
        }
        return result;
    }

    static BufferedImage artwork(Publication document, int page, Map<String, String> fields, int edge, boolean guides) {
        var surface = document.sublimationSurface.surface();
        double width = guides ? document.width : surface.widthMm();
        double height = guides ? document.height : surface.heightMm();
        double scale = edge / Math.max(width, height);
        int pixelWidth = Math.max(1, (int)Math.ceil(width * scale));
        int pixelHeight = Math.max(1, (int)Math.ceil(height * scale));
        var image = new BufferedImage(pixelWidth, pixelHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.scale(pixelWidth / width, pixelHeight / height);
            var renderer = new PublicationRenderer(document);
            if (guides) {
                g.setColor(Color.WHITE);
                g.fill(new java.awt.geom.Rectangle2D.Double(0, 0, width, height));
                renderer.artwork(g, page, fields);
                SublimationSheet.paintGuides(g, document, (float)(1.4 / scale));
            } else {
                g.translate(-document.sublimationBleed, -document.sublimationBleed);
                g.clip(SublimationSheet.printableOutline(document));
                renderer.artwork(g, page, fields);
            }
        } finally { g.dispose(); }
        return image;
    }

    private static Point2D pixel(SublimationSurface.Point point, int width, int height) {
        return new Point2D.Double(point.x() * width, point.y() * height);
    }

    private static void triangle(Graphics2D graphics, BufferedImage artwork, Point2D a, Point2D b, Point2D c,
                                 Point2D sourceOrigin, Point2D sourceRight, Point2D sourceDown,
                                 double left, double right, double height, boolean repeats) {
        var clip = new Path2D.Double();
        clip.moveTo(a.getX(), a.getY());
        clip.lineTo(b.getX(), b.getY());
        clip.lineTo(c.getX(), c.getY());
        clip.closePath();
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.clip(clip);
            double xx = (sourceRight.getX() - sourceOrigin.getX()) / (right - left);
            double yx = (sourceRight.getY() - sourceOrigin.getY()) / (right - left);
            var transform = new AffineTransform(xx, yx, (sourceDown.getX() - sourceOrigin.getX()) / height,
                    (sourceDown.getY() - sourceOrigin.getY()) / height,
                    sourceOrigin.getX() - xx * left, sourceOrigin.getY() - yx * left);
            g.transform(transform);
            g.drawImage(artwork, 0, 0, null);
            if (repeats) g.drawImage(artwork, artwork.getWidth(), 0, null);
        } finally {
            g.dispose();
        }
    }

    private static int blend(int photo, int ink) {
        double alpha = (ink >>> 24) / 255.0;
        double light = ((photo >> 16 & 255) * .2126 + (photo >> 8 & 255) * .7152 + (photo & 255) * .0722) / 255;
        int result = photo & 0xff000000;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int channel = (int)Math.round((photo >> shift & 255) * (1 - alpha)
                    + (ink >> shift & 255) * (.35 + .65 * light) * alpha);
            result |= channel << shift;
        }
        return result;
    }

    private SublimationProof() {}
}
