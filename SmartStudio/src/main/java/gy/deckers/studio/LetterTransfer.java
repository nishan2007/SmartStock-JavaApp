package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationRenderer;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.util.Locale;
import java.util.Map;

import static gy.deckers.studio.PublicationPrinting.POINTS_PER_MM;

/** One selected transfer, centered within the driver's printable rectangle. */
record LetterTransfer(boolean rotated, double width, double height, double availableWidth,
                      double availableHeight, double fit, double bleed) {
    static final double INSET_MM = 1;
    enum Mode { ACTUAL, FIT, CROP, RETRY, CANCEL }

    static boolean eligible(Publication p) {
        var s = p.print;
        return p.sublimationBleed != null && p.pages.size() == 1 && !p.pages.get(0).reference
                && s.quantity == 1 && !s.duplex && !s.booklet && !s.cutAndStack && s.skip == 0
                && p.mergeRows.isEmpty() && Math.abs(s.width - 215.9) < .01 && Math.abs(s.height - 279.4) < .01;
    }

    static LetterTransfer plan(Publication p, PageFormat page) throws PrinterException {
        if (!eligible(p) || Math.abs(page.getWidth() - 612) > 2 || Math.abs(page.getHeight() - 792) > 2)
            throw new PrinterException("Select Letter paper in portrait orientation for this transfer.");
        double aw = page.getImageableWidth() / POINTS_PER_MM, ah = page.getImageableHeight() / POINTS_PER_MM;
        double safeWidth = aw - 2 * INSET_MM, safeHeight = ah - 2 * INSET_MM;
        if (!(safeWidth > 0 && safeHeight > 0)) throw new PrinterException("The printer reported no usable printable area.");
        double w = p.width - 2 * p.sublimationBleed, h = p.height - 2 * p.sublimationBleed;
        // A sublimation page already includes the bleed on all four sides.
        double normal = Math.min(safeWidth / p.width, safeHeight / p.height);
        double turned = Math.min(safeWidth / p.height, safeHeight / p.width);
        boolean rotate = p.print.rotate && turned > normal;
        return new LetterTransfer(rotate, rotate ? h : w, rotate ? w : h, aw, ah,
                Math.min(1, rotate ? turned : normal), p.sublimationBleed);
    }

    boolean actualFits() { return width + 2 * bleed <= availableWidth + .001 && height + 2 * bleed <= availableHeight + .001; }
    double lostX() { return Math.max(0, width + 2 * bleed - availableWidth) / 2; }
    double lostY() { return Math.max(0, height + 2 * bleed - availableHeight) / 2; }

    Mode choose(Component owner) {
        String actual = actualFits() ? "Actual size (100%)" : "Actual size – change printer settings…";
        String fitLabel = String.format(Locale.ROOT, "Fit including bleed (%.2f%%)", fit * 100);
        String crop = "Actual size with edge cropping…";
        String message = "Finished design on Letter: " + PrintCheck.size(width, height)
                + "\nPrintable area: " + PrintCheck.size(availableWidth, availableHeight)
                + "\nFit keeps all artwork and bleed with 1 mm clearance inside the printable area."
                + "\nFinished size after fitting: " + PrintCheck.size(width * fit, height * fit)
                + "\nThe transfer will be centered. Cut marks are omitted."
                + (actualFits() ? "" : "\nFor full size without cropping, enable borderless Letter if supported.");
        Object[] options = actualFits() ? new Object[]{fitLabel, actual, "Cancel"}
                : new Object[]{fitLabel, actual, crop, "Cancel"};
        int choice = JOptionPane.showOptionDialog(owner, message, "One Letter sheet",
                JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice == 0) return Mode.FIT;
        if (choice == 1) return actualFits() ? Mode.ACTUAL : Mode.RETRY;
        if (actualFits() || choice != 2) return Mode.CANCEL;
        String warning = String.format(Locale.ROOT,
                "Printing at 100%% removes %.3f mm from each side and %.3f mm from the top and bottom.\n"
                + "%s Print anyway?", lostX(), lostY(), lostX() > bleed || lostY() > bleed
                        ? "This cuts into the finished design." : "This trims the bleed.");
        return JOptionPane.showOptionDialog(owner, warning, "Confirm cropped transfer",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null,
                new Object[]{"Print cropped", "Cancel"}, "Cancel") == 0 ? Mode.CROP : Mode.CANCEL;
    }

    Printable printable(Publication p, Mode mode) throws PrinterException {
        if (mode == Mode.ACTUAL && !actualFits()) throw new PrinterException("Actual size requires a larger printable area.");
        if (mode != Mode.ACTUAL && mode != Mode.FIT && mode != Mode.CROP) throw new IllegalArgumentException();
        var renderer = new PublicationRenderer(p, Integer.MAX_VALUE);
        double scale = POINTS_PER_MM * (mode == Mode.FIT ? fit : 1);
        return (graphics, page, index) -> {
            if (index != 0) return Printable.NO_SUCH_PAGE;
            var current = plan(p, page);
            if (Math.abs(current.availableWidth - availableWidth) > .001
                    || Math.abs(current.availableHeight - availableHeight) > .001)
                throw new PrinterException("Printer margins changed. Review the transfer again.");
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                var area = new Rectangle2D.Double(page.getImageableX(), page.getImageableY(),
                        page.getImageableWidth(), page.getImageableHeight());
                g.clip(area);
                g.translate(area.getCenterX(), area.getCenterY());
                g.scale(scale, scale);
                if (rotated) g.rotate(Math.PI / 2);
                g.translate(-p.width / 2, -p.height / 2);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                renderer.page(g, 0, Map.of());
            } finally { g.dispose(); }
            return Printable.PAGE_EXISTS;
        };
    }
}
