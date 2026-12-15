package publishing;

import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A measured transfer surface and its calibrated product views. Coordinates are normalized. */
public record SublimationSurface(String id, String name, Kind kind, double widthMm, double heightMm,
                                 double bleedMm, boolean mirror, List<Point> outline, List<Point> safeArea,
                                 List<List<Point>> exclusions, List<View> views, boolean verified) {
    public enum Kind { FLAT, SHAPED, WRAP, TAPERED_WRAP }
    public record Point(double x, double y) {}
    public record View(String name, String asset, double from, double to, List<Point> top,
                       List<Point> bottom, List<Point> mask) {}
    public record Binding(long itemId, Long variantId, long revision, SublimationSurface surface, SublimationModel model) {
        public Binding(long itemId, Long variantId, long revision, SublimationSurface surface) {
            this(itemId, variantId, revision, surface, null);
        }
    }

    public void validate() {
        if (id == null || !id.matches("[a-z0-9][a-z0-9-]{0,39}") || name == null || name.isBlank()
                || name.length() > 60 || kind == null)
            throw new IllegalArgumentException("Enter a valid surface name and identifier.");
        if (!(widthMm > 0 && heightMm > 0 && bleedMm >= .5 && bleedMm <= 25
                && widthMm + 2 * bleedMm <= 5080 && heightMm + 2 * bleedMm <= 5080))
            throw new IllegalArgumentException("Enter valid finished dimensions and bleed in millimetres.");
        polygon(outline);
        polygon(safeArea);
        if (!inside(safeArea, outline))
            throw new IllegalArgumentException("The safe area must fit inside the printable outline.");
        if (exclusions == null || exclusions.size() > 16 || views == null || views.size() > 4)
            throw new IllegalArgumentException("Too many exclusions or product views.");
        for (var exclusion : exclusions) {
            polygon(exclusion);
            if (!inside(exclusion, outline))
                throw new IllegalArgumentException("Exclusions must fit inside the printable outline.");
            Area overlap = new Area(path(exclusion));
            overlap.intersect(new Area(path(safeArea)));
            if (!overlap.isEmpty()) throw new IllegalArgumentException("Keep exclusions outside the safe area.");
        }
        boolean wrap = kind == Kind.WRAP || kind == Kind.TAPERED_WRAP;
        if (verified && (views.size() < (wrap ? 2 : 1) || wrap && exclusions.isEmpty()))
            throw new IllegalArgumentException("Verify the required photos and mark the seam or limits for a wrap.");
        Set<String> names = new HashSet<>();
        for (View view : views) {
            if (view == null || view.name == null || view.name.isBlank() || view.name.length() > 40
                    || !names.add(view.name) || view.asset == null || !view.asset.matches("[a-f0-9]{64}")
                    || !(view.from >= 0 && view.from < 1 && view.from < view.to
                        && view.to <= view.from + 1 && (wrap || view.to <= 1)))
                throw new IllegalArgumentException("Enter a distinct view name, photo and visible artwork interval.");
            polygon(view.mask);
            if (view.top == null || view.bottom == null || view.top.size() != view.bottom.size()
                    || view.top.size() < 2 || view.top.size() > 16 || wrap && view.top.size() < 3)
                throw new IllegalArgumentException("Provide matching calibration points along the top and bottom.");
            view.top.forEach(SublimationSurface::point);
            view.bottom.forEach(SublimationSurface::point);
            for (int i = 1; i < view.top.size(); i++) {
                Point a = view.top.get(i - 1), b = view.top.get(i);
                Point c = view.bottom.get(i - 1), d = view.bottom.get(i);
                if (cross(a, b, c) <= 1e-8 || cross(b, d, c) <= 1e-8)
                    throw new IllegalArgumentException("Calibration points must run left to right without crossing.");
            }
        }
    }

    private static double cross(Point a, Point b, Point c) {
        return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
    }

    private static boolean inside(List<Point> inner, List<Point> outer) {
        Area remainder = new Area(path(inner));
        remainder.subtract(new Area(path(outer)));
        return remainder.isEmpty();
    }

    private static void polygon(List<Point> points) {
        if (points == null || points.size() < 3 || points.size() > 64)
            throw new IllegalArgumentException("Each outline needs 3 to 64 points.");
        points.forEach(SublimationSurface::point);
        if (new Area(path(points)).isEmpty()) throw new IllegalArgumentException("An outline must enclose an area.");
    }

    private static void point(Point point) {
        if (point == null || !(point.x >= 0 && point.x <= 1 && point.y >= 0 && point.y <= 1))
            throw new IllegalArgumentException("Coordinates must be between 0 and 1.");
    }

    public static Shape path(List<Point> points) {
        var path = new Path2D.Double();
        path.moveTo(points.get(0).x, points.get(0).y);
        for (int i = 1; i < points.size(); i++) path.lineTo(points.get(i).x, points.get(i).y);
        path.closePath();
        return path;
    }
}
