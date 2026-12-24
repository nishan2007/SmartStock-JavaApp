package gy.deckers.studio;

import publishing.Publication;
import services.LanApiClient.SublimationTemplate;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.math.BigDecimal;
import java.util.Locale;
import publishing.SublimationSurface;
import services.LanApiClient.SublimationSetup;

/** All design coordinates are in millimetres, including on the preview. */
record SublimationSheet(double width, double height, double bleed) {
    static final Color OUTLINE = new Color(0xD3212D);
    static final double POINTS_PER_MM = 72 / 25.4;
    static final double DEFAULT_BLEED = 3;
    record FinishedSize(BigDecimal width, BigDecimal height) {}

    static FinishedSize finishedSize(SublimationTemplate template) {
        if (template == null || template.width() == null || template.height() == null || template.unit() == null) return null;
        String factor = switch (template.unit().strip().toUpperCase(Locale.ROOT)) {
            case "MM" -> "1";
            case "CM" -> "10";
            case "M" -> "1000";
            case "IN" -> "25.4";
            case "FT" -> "304.8";
            case "YD" -> "914.4";
            default -> null;
        };
        if (factor == null || template.width().signum() <= 0 || template.height().signum() <= 0) return null;
        BigDecimal millimetres = new BigDecimal(factor);
        return new FinishedSize(template.width().multiply(millimetres).stripTrailingZeros(),
                template.height().multiply(millimetres).stripTrailingZeros());
    }

    static SublimationSheet from(SublimationTemplate template, double bleed) {
        FinishedSize size = finishedSize(template);
        if (size == null) return null;
        double width = size.width().doubleValue();
        double height = size.height().doubleValue();
        double maxMillimetres = 14400 / POINTS_PER_MM;
        if (!(width > 0 && height > 0 && bleed >= .5 && bleed <= 25
                && width + 2 * bleed <= maxMillimetres && height + 2 * bleed <= maxMillimetres)) return null;
        return new SublimationSheet(width, height, bleed);
    }

    double pageWidth() { return width + 2 * bleed; }
    double pageHeight() { return height + 2 * bleed; }

    Publication document(SublimationTemplate template) {
        Publication publication = new Publication();
        publication.title = template.product();
        String unit = template.unit().strip().toUpperCase(Locale.ROOT);
        publication.displayUnit = switch (unit) {
            case "IN", "CM", "FT" -> unit;
            default -> "MM";
        };
        publication.width = pageWidth();
        publication.height = pageHeight();
        publication.sublimationBleed = bleed;
        publication.sublimationPlaqueShape = PlaqueGuide.identify(template);
        double[] letter = BusinessCardPaper.size("Letter", 0, 0);
        publication.print.width = letter[0];
        publication.print.height = letter[1];
        publication.sublimationHeatingPresets = template.heatingPresets() == null ? null : template.heatingPresets().clone();
        publication.template = true;
        publication.pages.get(0).name = "Design 1";
        publication.validate();
        return publication;
    }

    static void paintTrim(Graphics2D graphics, Publication document, float width) {
        graphics.setColor(OUTLINE);
        graphics.setStroke(new BasicStroke(width));
        graphics.draw(printableOutline(document));
    }

    static void paintGuides(Graphics2D graphics, Publication document, float width) {
        paintTrim(graphics, document, width);
        if (document.sublimationSurface == null) return;
        var surface = document.sublimationSurface.surface();
        graphics.setColor(new Color(0x007166));
        graphics.setStroke(new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                1, new float[]{width * 3, width * 2}, 0));
        graphics.draw(sheetShape(document, surface.safeArea()));
        graphics.setColor(new Color(0xB05713));
        for (var exclusion : surface.exclusions()) graphics.draw(sheetShape(document, exclusion));
    }

    static Shape printableOutline(Publication document) {
        if (document.sublimationSurface != null) return sheetShape(document, document.sublimationSurface.surface().outline());
        double inset = document.sublimationBleed;
        return PlaqueGuide.outline(document.sublimationPlaqueShape, inset, inset,
                document.width - 2 * inset, document.height - 2 * inset);
    }

    private static Shape sheetShape(Publication document, java.util.List<SublimationSurface.Point> points) {
        var surface = document.sublimationSurface.surface();
        var transform = AffineTransform.getTranslateInstance(document.sublimationBleed, document.sublimationBleed);
        transform.scale(surface.widthMm(), surface.heightMm());
        return transform.createTransformedShape(SublimationSurface.path(points));
    }

    static boolean outsideSafeArea(Publication document, int page) {
        if (document.sublimationSurface == null || document.pages.get(page).reference) return false;
        var safe = new Area(sheetShape(document, document.sublimationSurface.surface().safeArea()));
        return document.pages.get(page).objects.stream().filter(element -> !element.hidden)
                .filter(element -> switch (element.type) {
                    case "TEXT", "BARCODE", "QR" -> true;
                    default -> false;
                }).anyMatch(element -> {
                    var bounds = new Rectangle2D.Double(element.x, element.y, element.width, element.height);
                    var transform = AffineTransform.getRotateInstance(Math.toRadians(element.rotation),
                            bounds.getCenterX(), bounds.getCenterY());
                    var remainder = new Area(transform.createTransformedShape(bounds));
                    remainder.subtract(safe);
                    return !remainder.isEmpty();
                });
    }

    static boolean matchesSurface(Publication document, SublimationSurface surface) {
        return surface != null && document.sublimationBleed != null
                && Math.abs(document.width - 2 * document.sublimationBleed - surface.widthMm()) <= .00001
                && Math.abs(document.height - 2 * document.sublimationBleed - surface.heightMm()) <= .00001;
    }

    static void bind(Publication document, SublimationTemplate template, SublimationSetup setup, SublimationSurface surface) {
        if (!matchesSurface(document, surface))
            throw new IllegalArgumentException("The selected surface must match the current finished dimensions.");
        document.sublimationSurface = new SublimationSurface.Binding(template.itemId(), template.variantId(),
                setup.revision(), surface, setup.model() == null ? null : setup.model().forSurface(surface.id()));
        for (var view : surface.views()) document.assets.put(view.asset(), setup.photos().get(view.asset()));
        document.validate();
    }

    Publication document(SublimationTemplate template, SublimationSetup setup, SublimationSurface surface) {
        Publication document = document(template);
        document.title = template.product() + " · " + (template.variantId() == null ? "" : template.variant() + " · ") + surface.name();
        if (document.title.length() > 200) document.title = document.title.substring(0, 200);
        bind(document, template, setup, surface);
        return document;
    }

    static Publication withBleed(Publication document, double bleed) {
        Publication next = document.copy();
        double shift = bleed - next.sublimationBleed;
        next.sublimationBleed = bleed;
        next.width += 2 * shift;
        next.height += 2 * shift;
        shiftArtwork(next, shift);
        next.validate();
        return next;
    }

    static boolean updateFinishedSize(Publication saved, SublimationTemplate template) {
        // Linked mockups use the physical dimensions of their verified print surface.
        if (saved.sublimationSurface != null) return false;
        var sheet = from(template, saved.sublimationBleed);
        if (sheet == null) return false;
        boolean resized = Math.abs(sheet.pageWidth() - saved.width) > .00001
                || Math.abs(sheet.pageHeight() - saved.height) > .00001;
        if (resized) {
            saved.width = sheet.pageWidth();
            saved.height = sheet.pageHeight();
            saved.validate();
        }
        PlaqueGuide.applySelection(saved, template);
        return resized;
    }

    static Publication applyCatalogSize(Publication saved, Publication selection) {
        if (selection == null) return saved.copy();
        Publication next = saved.copy();
        double shift = selection.sublimationBleed - saved.sublimationBleed;
        next.width = selection.width;
        next.height = selection.height;
        next.displayUnit = selection.displayUnit;
        next.sublimationBleed = selection.sublimationBleed;
        next.sublimationHeatingPresets = selection.sublimationHeatingPresets;
        next.sublimationSurface = selection.sublimationSurface;
        next.sublimationPlaqueShape = selection.sublimationPlaqueShape;
        for (var asset : selection.assets.entrySet()) {
            if (!next.assetFiles.containsKey(asset.getKey())) next.assets.putIfAbsent(asset.getKey(), asset.getValue());
        }
        shiftArtwork(next, shift);
        next.validate();
        return next;
    }

    private static void shiftArtwork(Publication next, double shift) {
        if (shift == 0) return;
        for (Publication.Page page : next.allPages()) {
            page.horizontalGuides.replaceAll(y -> y + shift);
            page.verticalGuides.replaceAll(x -> x + shift);
            for (Publication.Element element : page.objects) {
                element.x += shift;
                element.y += shift;
            }
        }
    }
}
