package gy.deckers.studio;

import publishing.Publication;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.regex.Pattern;

/** One translation in millimetres for the packed transfers on every sheet. */
final class TransferPlacement {
    private static final Pattern CUP = Pattern.compile("(?i)\\b(cups?|mugs?|tumblers?|teacups?)\\b");
    final double paperWidth, paperHeight;
    final Rectangle2D original;
    private final double left, top, right, bottom;
    private final double offsetX, offsetY;
    private double x, y;

    static boolean enabled(Publication job) {
        var s = job.print;
        if (job.sublimationBleed == null || s.duplex || s.booklet || s.skip != 0
                || s.cutAndStack || !job.mergeRows.isEmpty() || CUP.matcher(job.title).find()) return false;
        return job.sublimationSurface == null || !CUP.matcher(job.sublimationSurface.surface().name()).find();
    }

    TransferPlacement(Publication job, Point2D saved) {
        var s = job.print;
        paperWidth = s.width;
        paperHeight = s.height;
        original = PublicationPrinting.requiredArea(job);
        offsetX = s.offsetX;
        offsetY = s.offsetY;
        // Marks may extend into the margins. Keep the transfer itself inside them.
        double marks = s.cropMarks ? PublicationPrinting.MARK_REACH_MM : 0;
        left = Math.max(0, s.left - marks);
        top = Math.max(0, s.top - marks);
        right = paperWidth - Math.max(0, s.right - marks) - original.getWidth();
        bottom = paperHeight - Math.max(0, s.bottom - marks) - original.getHeight();
        if (saved == null) reset();
        else move(saved.getX(), saved.getY());
    }

    void reset() { move(left, top); }
    void move(double newX, double newY) {
        x = Math.max(left, Math.min(right, newX));
        y = Math.max(top, Math.min(bottom, newY));
    }
    Point2D position() { return new Point2D.Double(x, y); }
    double dx() { return x - original.getX(); }
    double dy() { return y - original.getY(); }
    void apply(Publication job) {
        job.print.offsetX = offsetX + dx();
        job.print.offsetY = offsetY + dy();
    }
}
