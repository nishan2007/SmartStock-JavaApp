package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationRenderer;

import javax.print.PrintService;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.*;
import java.awt.*;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** One centered card per Letter sheet, with a common painter for both sides. */
final class GreetingCardSheets {
    static final Sides DUPLEX = Sides.TWO_SIDED_SHORT_EDGE;
    private static final double POINTS = 72 / 25.4;
    private static final double MARK_REACH = 3;

    enum Fold {
        SIDE("Side fold"), TOP("Top fold");
        private final String label;
        Fold(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    enum Size {
        LETTER("Full Letter", 5.5, 8.5), FIVE_BY_SEVEN("5 × 7 inches", 5, 7);
        private final String label;
        final double shortSide;
        final double longSide;
        Size(String label, double shortSide, double longSide) {
            this.label = label;
            this.shortSide = shortSide * 25.4;
            this.longSide = longSide * 25.4;
        }
        @Override public String toString() { return label; }
    }

    record Setup(Fold fold, Size size) {
        boolean sideFold() { return fold == Fold.SIDE; }
        double panelWidth() { return sideFold() ? size.shortSide : size.longSide; }
        double panelHeight() { return sideFold() ? size.longSide : size.shortSide; }
        double sheetWidth() { return sideFold() ? 279.4 : 215.9; }
        double sheetHeight() { return sideFold() ? 215.9 : 279.4; }
        List<String> panels() {
            return sideFold() ? List.of("Front", "Back", "Inside Left", "Inside Right")
                    : List.of("Front", "Back", "Inside Top", "Inside Bottom");
        }
    }

    static final Setup DEFAULT = new Setup(Fold.SIDE, Size.LETTER);

    static Publication blank(Setup setup) {
        Publication card = new Publication();
        card.title = "Untitled greeting card";
        card.displayUnit = "IN";
        card.width = setup.panelWidth();
        card.height = setup.panelHeight();
        card.print.width = setup.sheetWidth();
        card.print.height = setup.sheetHeight();
        card.pages.clear();
        for (String name : setup.panels()) {
            Publication.Page page = new Publication.Page();
            page.name = name;
            card.pages.add(page);
        }
        return card;
    }

    static Setup readSetup(Publication card) throws IOException {
        card.validate();
        for (Fold fold : Fold.values()) {
            for (Size size : Size.values()) {
                Setup setup = new Setup(fold, size);
                if (near(card.width, setup.panelWidth()) && near(card.height, setup.panelHeight())
                        && near(card.print.width, setup.sheetWidth()) && near(card.print.height, setup.sheetHeight())
                        && card.pages.stream().map(page -> page.name).toList().equals(setup.panels())
                        && card.pages.stream().noneMatch(page -> page.reference)
                        && card.mergeRows.isEmpty() && card.sublimationBleed == null) return setup;
            }
        }
        throw new IOException("Choose a valid four-panel Greeting Cards design (.ssgreet).");
    }

    private static boolean near(double actual, double expected) {
        return Math.abs(actual - expected) < .001;
    }

    private final Setup setup;
    private final PublicationRenderer renderer;
    private final Rectangle2D trim;

    GreetingCardSheets(Publication card, Setup setup, int imageLimit) {
        this.setup = setup;
        renderer = new PublicationRenderer(card, imageLimit);
        double width = setup.sideFold() ? 2 * setup.panelWidth() : setup.panelWidth();
        double height = setup.sideFold() ? setup.panelHeight() : 2 * setup.panelHeight();
        trim = new Rectangle2D.Double((setup.sheetWidth() - width) / 2,
                (setup.sheetHeight() - height) / 2, width, height);
    }

    void paint(Graphics2D target, int side, boolean guide) {
        Graphics2D g = (Graphics2D) target.create();
        try {
            g.setColor(Color.WHITE);
            g.fill(new Rectangle2D.Double(0, 0, setup.sheetWidth(), setup.sheetHeight()));
            paintPanel(g, side == 0 ? 1 : 2, trim.getX(), trim.getY(), side == 0 && !setup.sideFold());
            paintPanel(g, side == 0 ? 0 : 3,
                    setup.sideFold() ? trim.getCenterX() : trim.getX(),
                    setup.sideFold() ? trim.getY() : trim.getCenterY(), false);
            if (setup.size() == Size.FIVE_BY_SEVEN) paintTrimMarks(g);
            if (guide) paintGuide(g);
        } finally {
            g.dispose();
        }
    }

    private void paintPanel(Graphics2D target, int page, double x, double y, boolean rotate) {
        Graphics2D panel = (Graphics2D) target.create();
        try {
            panel.translate(x, y);
            if (rotate) {
                panel.translate(setup.panelWidth(), setup.panelHeight());
                panel.rotate(Math.PI);
            }
            renderer.page(panel, page, Map.of());
        } finally {
            panel.dispose();
        }
    }

    private void paintTrimMarks(Graphics2D g) {
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(.15f));
        for (int dx : new int[]{-1, 1}) {
            double x = dx < 0 ? trim.getMinX() : trim.getMaxX();
            for (int dy : new int[]{-1, 1}) {
                double y = dy < 0 ? trim.getMinY() : trim.getMaxY();
                g.draw(new Line2D.Double(x + dx, y, x + dx * MARK_REACH, y));
                g.draw(new Line2D.Double(x, y + dy, x, y + dy * MARK_REACH));
            }
        }
    }

    private void paintGuide(Graphics2D g) {
        g.setColor(StudioVisuals.PURPLE);
        g.setStroke(new BasicStroke(.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                10, new float[]{2, 2}, 0));
        g.draw(setup.sideFold()
                ? new Line2D.Double(trim.getCenterX(), trim.getMinY(), trim.getCenterX(), trim.getMaxY())
                : new Line2D.Double(trim.getMinX(), trim.getCenterY(), trim.getMaxX(), trim.getCenterY()));
    }

    void writePdf(Path path) throws IOException {
        PublicationPdf.writeSheets(path, setup.sheetWidth(), setup.sheetHeight(), DUPLEX,
                0, 1, (graphics, side) -> paint(graphics, side, false));
    }

    PrintRequestAttributeSet printSettings() {
        var settings = new HashPrintRequestAttributeSet();
        settings.add(MediaSizeName.NA_LETTER);
        settings.add(DUPLEX);
        settings.add(setup.sideFold() ? OrientationRequested.LANDSCAPE : OrientationRequested.PORTRAIT);
        return settings;
    }

    void checkDuplex(PrintService service, PrintRequestAttributeSet settings) throws PrinterException {
        var context = new HashPrintRequestAttributeSet(settings);
        context.remove(Sides.class);
        if (service == null || !DUPLEX.equals(settings.get(Sides.class))
                || !service.isAttributeValueSupported(DUPLEX, null, context)) {
            throw new PrinterException("Select short-edge duplex on a duplex printer, or use Export PDF.");
        }
    }

    PrintCheck.Report checkMedia(PageFormat page) throws PrinterException {
        if (Math.abs(page.getWidth() - setup.sheetWidth() * POINTS) > 2
                || Math.abs(page.getHeight() - setup.sheetHeight() * POINTS) > 2)
            throw new PrinterException("Choose Letter paper in " + (setup.sideFold() ? "landscape" : "portrait") + ".");
        Rectangle2D area = new Rectangle2D.Double(page.getImageableX() / POINTS,
                page.getImageableY() / POINTS, page.getImageableWidth() / POINTS, page.getImageableHeight() / POINTS);
        double reach = setup.size() == Size.FIVE_BY_SEVEN ? MARK_REACH + .1 : 0;
        var required = new Rectangle2D.Double(trim.getX() - reach, trim.getY() - reach,
                trim.getWidth() + 2 * reach, trim.getHeight() + 2 * reach);
        var tolerance = new Rectangle2D.Double(area.getX() - .05, area.getY() - .05,
                area.getWidth() + .1, area.getHeight() + .1);
        List<String> warnings = tolerance.contains(required) ? List.of() : List.of(
                "The printer's margins may clip artwork or trim marks. The card will stay centered at actual size.");
        return new PrintCheck.Report(List.of("Letter · Short-edge duplex",
                "Printable area " + PrintCheck.size(area.getWidth(), area.getHeight())), warnings);
    }

    Printable printable() {
        return (graphics, page, index) -> {
            if (index < 0 || index > 1) return Printable.NO_SUCH_PAGE;
            checkMedia(page);
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.clip(new Rectangle2D.Double(page.getImageableX(), page.getImageableY(),
                        page.getImageableWidth(), page.getImageableHeight()));
                g.scale(POINTS, POINTS);
                paint(g, index, false);
            } finally {
                g.dispose();
            }
            return Printable.PAGE_EXISTS;
        };
    }
}
