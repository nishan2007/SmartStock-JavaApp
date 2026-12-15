package gy.deckers.studio;

import publishing.Publication;
import services.LanApiClient.SublimationTemplate;

import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.Locale;

/** Front-face estimates from SmartStock/website/src/plaqueGeometry.mjs, excluding stands and ornaments. */
final class PlaqueGuide {
    private PlaqueGuide() {}

    // Shared files are keyed by item. Never resize an existing design to infer its variant.
    static void applySelection(Publication document, SublimationTemplate template) {
        String shape = identify(template);
        if (shape == null || document.sublimationSurface != null) return;
        var sheet = SublimationSheet.from(template, document.sublimationBleed);
        if (sheet != null && Math.abs(sheet.pageWidth() - document.width) < .00001
                && Math.abs(sheet.pageHeight() - document.height) < .00001)
            document.sublimationPlaqueShape = shape;
    }

    static String identify(SublimationTemplate template) {
        if (template == null) return null;
        String name = (template.product() + " " + template.variant() + " " + template.color())
                .toLowerCase(Locale.ROOT).replace('-', ' ');
        if (!name.contains("plaque")) return null;
        if (name.contains("blue flame")) return "flame";
        if (name.contains("diamond")) return "diamond";
        if (name.contains("star")) return "star";
        if (name.contains("heart")) return "heart";
        if (name.contains("irregular pentagon")) return "pentagon";
        if (name.contains("rounded pentagon")) return "rounded";
        if (name.contains("pointed top")) return "pointed";
        if (name.contains("curved top")) return "curved";
        if (name.contains("shield")) return "shield";
        return null;
    }

    static Shape outline(String shape, double x, double y, double width, double height) {
        var path = new Path2D.Double();
        switch (shape == null ? "" : shape) {
            case "diamond" -> {
                path.moveTo(.5, 0);
                path.quadTo(.54, 0, .58, .05);
                path.lineTo(.96, .46);
                path.quadTo(1, .5, .96, .55);
                path.lineTo(.56, .97);
                path.quadTo(.5, 1, .44, .97);
                path.lineTo(.04, .55);
                path.quadTo(0, .5, .04, .46);
                path.lineTo(.44, .05);
                path.quadTo(.47, 0, .5, 0);
            }
            case "star" -> {
                path.moveTo(.48, 0);
                path.lineTo(.65, .19);
                path.lineTo(1, .18);
                path.lineTo(.87, .97);
                path.lineTo(.4, 1);
                path.lineTo(.15, .48);
                path.lineTo(.25, .3);
                path.lineTo(0, .19);
                path.lineTo(.35, .19);
            }
            case "flame" -> {
                path.moveTo(.6, .14);
                path.curveTo(.98, .36, 1, .72, .68, 1);
                path.lineTo(.28, 1);
                path.lineTo(0, .46);
            }
            case "pentagon" -> {
                path.moveTo(.32, 0);
                path.lineTo(.96, .43);
                path.lineTo(1, .68);
                path.lineTo(.75, 1);
                path.lineTo(.23, 1);
                path.lineTo(0, .69);
            }
            case "heart" -> {
                path.moveTo(.5, .12);
                path.curveTo(.23, -.12, 0, .02, 0, .35);
                path.curveTo(0, .64, .28, .86, .5, 1);
                path.curveTo(.72, .86, 1, .64, 1, .35);
                path.curveTo(1, .02, .77, -.12, .5, .12);
            }
            case "pointed" -> {
                path.moveTo(0, .01);
                path.quadTo(.54, -.02, 1, .3);
                path.lineTo(.83, 1);
                path.lineTo(.28, 1);
            }
            case "curved" -> {
                path.moveTo(0, .1);
                path.quadTo(.13, -.08, .4, .07);
                path.lineTo(1, .32);
                path.lineTo(.78, 1);
                path.lineTo(.27, 1);
            }
            case "rounded" -> {
                path.moveTo(.5, 0);
                path.quadTo(.54, 0, .59, .03);
                path.lineTo(.95, .23);
                path.quadTo(1, .27, 1, .33);
                path.quadTo(.98, .76, .78, .98);
                path.quadTo(.76, 1, .71, 1);
                path.lineTo(.29, 1);
                path.quadTo(.24, 1, .22, .98);
                path.quadTo(.02, .76, 0, .33);
                path.quadTo(0, .27, .05, .23);
                path.lineTo(.41, .03);
                path.quadTo(.46, 0, .5, 0);
            }
            case "shield" -> {
                path.moveTo(.5, 0);
                path.lineTo(.82, .14);
                path.quadTo(.84, .28, 1, .3);
                path.quadTo(.97, .67, .85, 1);
                path.lineTo(.15, 1);
                path.quadTo(.03, .67, 0, .3);
                path.quadTo(.16, .28, .18, .14);
            }
            default -> { return new Rectangle2D.Double(x, y, width, height); }
        }
        path.closePath();
        var transform = AffineTransform.getTranslateInstance(x, y);
        // Fit curve extrema to the printable dimensions.
        var bounds = new Area(path).getBounds2D();
        transform.scale(width / bounds.getWidth(), height / bounds.getHeight());
        transform.translate(-bounds.getX(), -bounds.getY());
        return transform.createTransformedShape(path);
    }
}
