package publishing;

import java.util.HashSet;
import java.util.List;

/** Measured blank geometry and physical print placement, stored in millimetres. */
public record SublimationModel(Shape shape, double widthMm, double heightMm, double depthMm,
                               String color, List<SublimationSurface.Point> outline,
                               List<Ring> profile, List<Placement> placements, boolean verified, List<Part> parts) {
    public SublimationModel(Shape shape, double widthMm, double heightMm, double depthMm, String color,
                            List<SublimationSurface.Point> outline, List<Ring> profile,
                            List<Placement> placements, boolean verified) {
        this(shape, widthMm, heightMm, depthMm, color, outline, profile, placements, verified, List.of());
    }

    public SublimationModel {
        parts = parts == null ? List.of() : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(parts));
    }

    public enum PartShape { BOX, ELLIPSOID, RING }
    /** Attached hardware or trim positioned relative to the center of the measured body. */
    public record Part(PartShape shape, double xMm, double yMm, double zMm, double widthMm,
                       double heightMm, double depthMm, double angleDegrees, String color) {}
    public enum Shape { PANEL, ROUND }
    public enum Face { FRONT, BACK, WRAP }
    public record Ring(double heightMm, double radiusMm, Double innerRadiusMm) {
        public Ring(double heightMm, double radiusMm) { this(heightMm, radiusMm, null); }
    }
    /** Face offsets are measured from center (horizontal) and from the bottom (vertical).
     * Wrap angles start at the rear seam and grow towards the viewer's right on the front. */
    public record UvRow(double heightMm, List<SublimationSurface.Point> points) {}
    public record Placement(String surfaceId, Face face, double xMm, double bottomMm,
                            double startDegrees, double sweepDegrees, List<UvRow> uvRows) {
        public Placement(String surfaceId, Face face, double xMm, double bottomMm,
                         double startDegrees, double sweepDegrees) {
            this(surfaceId, face, xMm, bottomMm, startDegrees, sweepDegrees, List.of());
        }

        public Placement {
            uvRows = uvRows == null ? List.of() : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(uvRows));
        }
    }

    public SublimationModel forSurface(String surfaceId) {
        var mapping = placements.stream().filter(p -> p.surfaceId().equals(surfaceId)).toList();
        return mapping.isEmpty() ? null : new SublimationModel(shape, widthMm, heightMm, depthMm, color,
                outline, profile, mapping, verified, parts);
    }

    public void validate(List<SublimationSurface> surfaces) {
        check(shape != null && positive(widthMm) && positive(heightMm) && positive(depthMm)
                && color != null && color.matches("#[0-9a-fA-F]{6}")
                && outline != null && profile != null && placements != null && placements.size() <= 8,
                "Enter the measured blank dimensions, shape and color.");
        check(parts.size() <= 16, "A blank supports up to 16 accessory parts.");
        for (var part : parts) {
            check(part != null && part.shape() != null && positive(part.widthMm()) && positive(part.heightMm())
                    && positive(part.depthMm()) && part.color() != null && part.color().matches("#[0-9a-fA-F]{6}")
                    && between(part.xMm(), -widthMm, widthMm) && between(part.yMm(), -heightMm, heightMm)
                    && between(part.zMm(), -depthMm, depthMm) && between(part.angleDegrees(), -360, 360),
                    "Enter accessory dimensions, offsets, angle and color within the blank's limits.");
        }
        if (shape == Shape.PANEL) {
            check(profile.isEmpty() && outline.size() >= 3 && outline.size() <= 64,
                    "Trace the outline of the blank.");
            for (var point : outline) {
                check(point != null && between(point.x(), 0, 1) && between(point.y(), 0, 1),
                        "Outline coordinates must be between zero and one.");
            }
            check(!new java.awt.geom.Area(SublimationSurface.path(outline)).isEmpty(), "The blank outline must enclose an area.");
        } else {
            check(outline.isEmpty() && profile.size() >= 2 && profile.size() <= 64
                    && widthMm == depthMm, "Enter a circular profile with matching width and depth.");
            double previous = -1;
            double maxRadius = 0;
            int innerRings = 0;
            for (var ring : profile) {
                check(ring != null && between(ring.heightMm(), 0, heightMm) && ring.heightMm() > previous
                        && between(ring.radiusMm(), 0, widthMm / 2), "Enter profile heights from bottom to top.");
                if (ring.innerRadiusMm() != null) {
                    check(ring.heightMm() > 0 && ring.innerRadiusMm() > 0 && ring.innerRadiusMm() < ring.radiusMm(),
                            "An inner radius must fit inside the body and above the base.");
                    innerRings++;
                } else {
                    check(innerRings == 0, "Continue the inner profile to the top of the blank.");
                }
                previous = ring.heightMm();
                maxRadius = Math.max(maxRadius, ring.radiusMm());
            }
            check(innerRings != 1, "An inner profile needs at least two rings.");
            check(profile.get(0).heightMm() == 0 && previous == heightMm && maxRadius == widthMm / 2,
                    "The profile must span the measured height and diameter.");
        }
        var seen = new HashSet<String>();
        for (var placement : placements) {
            check(placement != null && placement.face() != null && seen.add(placement.surfaceId()),
                    "Map each print surface once.");
            var surface = surfaces.stream().filter(s -> s.id().equals(placement.surfaceId())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Select an existing print surface."));
            boolean wrap = surface.kind() == SublimationSurface.Kind.WRAP || surface.kind() == SublimationSurface.Kind.TAPERED_WRAP;
            check(between(placement.bottomMm(), 0, heightMm - surface.heightMm() + .001)
                    && (placement.face() == Face.WRAP) == wrap,
                    "The printable area must fit the blank and match the surface type.");
            if (placement.face() == Face.WRAP) {
                check(shape == Shape.ROUND && between(placement.startDegrees(), 0, 360)
                        && between(placement.sweepDegrees(), .01, 360), "Enter a valid round blank and wrap angle.");
                validateWrapMap(placement, surface);
                check(!verified || surface.kind() != SublimationSurface.Kind.TAPERED_WRAP || !placement.uvRows().isEmpty(),
                        "Calibrate the tapered wrap against the flattened template before verifying it.");
            } else {
                double margin = (widthMm - surface.widthMm()) / 2 + .001;
                check(shape == Shape.PANEL && placement.uvRows().isEmpty() && between(placement.xMm(), -margin, margin),
                        "The printable area must fit the face of the blank.");
                if (verified) validateFaceOutline(placement, surface);
            }
            check(!verified || surface.verified(), "Verify each mapped print surface before verifying the model.");
        }
        check(!verified || !surfaces.isEmpty() && placements.size() == surfaces.size(),
                "Map every print surface before verifying the model.");
    }

    public SublimationModel draft() {
        return verified ? new SublimationModel(shape, widthMm, heightMm, depthMm, color, outline, profile, placements, false, parts) : this;
    }

    private void validateFaceOutline(Placement placement, SublimationSurface surface) {
        double x = .5 + (placement.xMm() - surface.widthMm() / 2) / widthMm;
        boolean back = placement.face() == Face.BACK;
        double y = 1 - (placement.bottomMm() + surface.heightMm()) / heightMm;
        var fit = new java.awt.geom.AffineTransform();
        fit.translate(back ? 1 - x : x, y);
        fit.scale((back ? -1 : 1) * surface.widthMm() / widthMm, surface.heightMm() / heightMm);
        var area = new java.awt.geom.Area(fit.createTransformedShape(SublimationSurface.path(surface.outline())));
        area.subtract(new java.awt.geom.Area(SublimationSurface.path(outline)));
        check(area.isEmpty(), "The printable outline must fit within the measured face of the blank.");
    }

    private static void validateWrapMap(Placement placement, SublimationSurface surface) {
        var rows = placement.uvRows();
        if (rows.isEmpty()) return;
        check(rows.size() >= 2 && rows.size() <= 64, "Add at least two wrap mapping rows.");
        int columns = 0;
        double previous = Double.NEGATIVE_INFINITY;
        UvRow previousRow = null;
        for (var row : rows) {
            check(row != null && row.points() != null && row.points().size() >= 2 && row.points().size() <= 49
                    && (columns == 0 || row.points().size() == columns)
                    && Double.isFinite(row.heightMm()) && row.heightMm() > previous,
                    "Wrap mapping rows must increase in height and have the same number of points.");
            columns = row.points().size();
            previous = row.heightMm();
            for (var point : row.points()) {
                check(point != null && between(point.x(), 0, 1) && between(point.y(), 0, 1),
                        "Wrap mapping coordinates must be between zero and one.");
            }
            if (previousRow != null) {
                for (int i = 1; i < columns; i++) {
                    var a = previousRow.points().get(i - 1);
                    var b = previousRow.points().get(i);
                    var c = row.points().get(i - 1);
                    var d = row.points().get(i);
                    check(turn(a, b, c) < 0 && turn(b, d, c) < 0,
                            "Wrap mapping points must run left to right without folding.");
                }
            }
            previousRow = row;
        }
        check(Math.abs(rows.get(0).heightMm() - placement.bottomMm()) < .001
                && Math.abs(previous - placement.bottomMm() - surface.heightMm()) < .001,
                "The first and last mapping rows must match the bottom and top of the printable band.");
    }

    private static double turn(SublimationSurface.Point a, SublimationSurface.Point b, SublimationSurface.Point c) {
        return (b.x() - a.x()) * (c.y() - a.y()) - (b.y() - a.y()) * (c.x() - a.x());
    }

    private static boolean positive(double size) { return size > 0 && size <= 5080; }
    private static boolean between(double value, double min, double max) { return value >= min && value <= max; }
    private static void check(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
