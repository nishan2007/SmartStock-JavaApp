package gy.deckers.studio;

import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;

/** Source coordinates are fractions so the original image can be restored after a crop. */
record PictureCrop(double x, double y, double width, double height) {
    static final PictureCrop FULL = new PictureCrop(0, 0, 1, 1);

    boolean valid() {
        return Double.isFinite(x + y + width + height) && x >= 0 && x < 1 && y >= 0 && y < 1 && width > 0 && height > 0
                && x + width <= 1.000001 && y + height <= 1.000001;
    }

    Rectangle2D boundsAfterCrop(Rectangle2D current, double rotation, PictureCrop prior) {
        double scaleX = current.getWidth() / prior.width;
        double scaleY = current.getHeight() / prior.height;
        double newWidth = width * scaleX;
        double newHeight = height * scaleY;
        var center = new Point2D.Double(current.getX() + (x - prior.x) * scaleX + newWidth / 2,
                current.getY() + (y - prior.y) * scaleY + newHeight / 2);
        AffineTransform.getRotateInstance(Math.toRadians(rotation), current.getCenterX(), current.getCenterY())
                .transform(center, center);
        return new Rectangle2D.Double(center.x - newWidth / 2, center.y - newHeight / 2, newWidth, newHeight);
    }

    BufferedImage region(BufferedImage source) {
        if (equals(FULL)) return source;
        int pixelX = Math.min(source.getWidth() - 1, (int)Math.floor(x * source.getWidth()));
        int pixelY = Math.min(source.getHeight() - 1, (int)Math.floor(y * source.getHeight()));
        int right = Math.min(source.getWidth(), (int)Math.ceil((x + width) * source.getWidth()));
        int bottom = Math.min(source.getHeight(), (int)Math.ceil((y + height) * source.getHeight()));
        return source.getSubimage(pixelX, pixelY, Math.max(1, right - pixelX), Math.max(1, bottom - pixelY));
    }
}
