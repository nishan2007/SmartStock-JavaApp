package gy.deckers.studio;

import de.rototor.pdfbox.graphics2d.PdfBoxGraphics2D;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.util.Matrix;
import publishing.Publication;
import publishing.PublicationRenderer;

import javax.print.attribute.standard.MediaSizeName;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.awt.print.Printable;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** Geometry in physical points, independent of printer resolution and preview zoom. */
final class TiledPosters {
    private static final double POINTS_PER_MM = PublicationPrinting.POINTS_PER_MM;
    private static final int MAX_SHEETS = 1000;
    private static final double MARK_BAND = 8;
    private static final double LABEL_BAND = 15;
    private static final double EPSILON = 1e-7;

    enum Stock {
        LETTER("Letter (8.5 × 11 in)", 8.5, 11, MediaSizeName.NA_LETTER),
        LEGAL("Legal (8.5 × 14 in)", 8.5, 14, MediaSizeName.NA_LEGAL),
        LEDGER("Ledger / Tabloid (11 × 17 in)", 11, 17, MediaSizeName.TABLOID),
        CUSTOM("Custom", 0, 0, null);

        private final String label;
        final double shortInches, longInches;
        final MediaSizeName media;

        Stock(String label, double shortInches, double longInches, MediaSizeName media) {
            this.label = label;
            this.shortInches = shortInches;
            this.longInches = longInches;
            this.media = media;
        }

        @Override public String toString() { return label; }
    }

    record Sheet(Stock stock, double shortEdge, double longEdge, boolean landscape) {
        Sheet {
            if (!Double.isFinite(shortEdge) || !Double.isFinite(longEdge)
                    || shortEdge <= 0 || shortEdge > longEdge || longEdge > 14400)
                throw new IllegalArgumentException("Enter positive paper edges in order, up to 200 inches per edge.");
        }

        PageFormat format(double margin) {
            if (!Double.isFinite(margin) || margin < 0 || margin >= shortEdge / 2)
                throw new IllegalArgumentException("The sheet margins leave no printable area.");
            Paper paper = new Paper();
            paper.setSize(shortEdge, longEdge);
            paper.setImageableArea(margin, margin, shortEdge - 2 * margin, longEdge - 2 * margin);
            PageFormat page = new PageFormat();
            page.setPaper(paper);
            page.setOrientation(landscape ? PageFormat.LANDSCAPE : PageFormat.PORTRAIT);
            return page;
        }
    }

    record Options(List<Integer> pages, double overlap, boolean marks, boolean labels) {
        Options {
            pages = List.copyOf(pages);
            if (pages.isEmpty()) throw new IllegalArgumentException("Choose at least one printable design page.");
            if (!Double.isFinite(overlap) || overlap < 0)
                throw new IllegalArgumentException("Enter a valid overlap.");
        }
    }

    record Tile(int page, int row, int column, double x, double y, double width, double height) {}

    static final class Layout {
        final int rows, columns, count;
        final double width, height, usableWidth, usableHeight, x, y;
        private final double stepX, stepY;
        private final Options options;
        private final PageFormat format;

        Layout(Publication design, Options options, PageFormat format) {
            this.options = options;
            this.format = (PageFormat) format.clone();
            width = design.width * POINTS_PER_MM;
            height = design.height * POINTS_PER_MM;
            double markSpace = options.marks ? MARK_BAND : 0;
            double labelSpace = options.labels ? LABEL_BAND : 0;
            x = format.getImageableX() + markSpace;
            y = format.getImageableY() + markSpace;
            usableWidth = format.getImageableWidth() - 2 * markSpace;
            usableHeight = format.getImageableHeight() - 2 * markSpace - labelSpace;
            if (!(usableWidth > 0 && usableHeight > 0)
                    || format.getImageableX() < 0 || format.getImageableY() < 0
                    || format.getImageableX() + format.getImageableWidth() > format.getWidth() + EPSILON
                    || format.getImageableY() + format.getImageableHeight() > format.getHeight() + EPSILON)
                throw new IllegalArgumentException("The sheet has no usable printable area for the selected options.");
            stepX = usableWidth - options.overlap;
            stepY = usableHeight - options.overlap;
            if (!(stepX > 0 && stepY > 0))
                throw new IllegalArgumentException("Overlap must be smaller than the usable width and height of a sheet.");
            rows = sections(height, usableHeight, stepY);
            columns = sections(width, usableWidth, stepX);
            long total = (long) rows * columns * options.pages.size();
            if (total > MAX_SHEETS)
                throw new IllegalArgumentException("This layout exceeds 1,000 sheets. Choose larger paper, less overlap, or fewer design pages.");
            count = (int) total;
        }

        private static int sections(double length, double capacity, double step) {
            return (int) Math.min(MAX_SHEETS + 1, 1 + Math.ceil(Math.max(0, length - capacity - EPSILON) / step));
        }

        PageFormat format() { return (PageFormat) format.clone(); }

        Tile tile(int index) {
            java.util.Objects.checkIndex(index, count);
            int perPage = rows * columns;
            int row = index % perPage / columns, column = index % columns;
            double left = column * stepX, top = row * stepY;
            return new Tile(options.pages.get(index / perPage), row, column, left, top,
                    Math.min(usableWidth, width - left), Math.min(usableHeight, height - top));
        }

        double trimRight(Tile tile) { return tile.column == columns - 1 ? tile.width : stepX; }
        double trimBottom(Tile tile) { return tile.row == rows - 1 ? tile.height : stepY; }

        Printable printable(Publication design) {
            Painter painter = new Painter(design, 0);
            return (graphics, page, index) -> {
                if (index < 0 || index >= count) return Printable.NO_SUCH_PAGE;
                painter.paint((Graphics2D) graphics, this, index);
                return Printable.PAGE_EXISTS;
            };
        }

        String sheetLabel(int index) {
            Tile tile = tile(index);
            return "Page " + (tile.page + 1) + " · Row " + (tile.row + 1) + " · Column " + (tile.column + 1);
        }
    }

    static List<Integer> printablePages(Publication design) {
        var pages = IntStream.range(0, design.pages.size()).filter(i -> !design.pages.get(i).reference).boxed().toList();
        if (design.sublimationBleed == null || design.print.quantity <= 1) return pages;
        if ((long) pages.size() * design.print.quantity > MAX_SHEETS)
            throw new IllegalArgumentException("Reduce the number of copies to print at most 1,000 sheets.");
        return pages.stream().flatMap(i -> java.util.Collections.nCopies(design.print.quantity, i).stream()).toList();
    }

    static final class Painter {
        private final PublicationRenderer renderer;

        Painter(Publication design, int previewPixels) {
            renderer = new PublicationRenderer(design, previewPixels);
        }

        synchronized void paint(Graphics2D target, Layout layout, int index) {
            Tile tile = layout.tile(index);
            Graphics2D art = (Graphics2D) target.create();
            try {
                art.translate(layout.x, layout.y);
                art.clip(new Rectangle2D.Double(0, 0, tile.width, tile.height));
                art.translate(-tile.x, -tile.y);
                art.scale(POINTS_PER_MM, POINTS_PER_MM);
                renderer.page(art, tile.page, Map.of());
            } finally {
                art.dispose();
            }
            guides(target, layout, index);
        }

        static void guides(Graphics2D target, Layout layout, int index) {
            if (!layout.options.marks && !layout.options.labels) return;
            Tile tile = layout.tile(index);
            Graphics2D guides = (Graphics2D) target.create();
            try {
                double bottom = layout.y + layout.usableHeight;
                guides.setColor(Color.BLACK);
                guides.setStroke(new BasicStroke(.4f));
                if (layout.options.marks) {
                    double right = layout.x + layout.usableWidth;
                    for (double x : new double[]{layout.x, layout.x + layout.trimRight(tile)}) {
                        guides.draw(new Line2D.Double(x, layout.y - 7, x, layout.y - 2));
                        guides.draw(new Line2D.Double(x, bottom + 2, x, bottom + 7));
                    }
                    for (double y : new double[]{layout.y, layout.y + layout.trimBottom(tile)}) {
                        guides.draw(new Line2D.Double(layout.x - 7, y, layout.x - 2, y));
                        guides.draw(new Line2D.Double(right + 2, y, right + 7, y));
                    }
                    bottom += MARK_BAND;
                }
                if (layout.options.labels) {
                    guides.clip(new Rectangle2D.Double(layout.x, bottom, layout.usableWidth, LABEL_BAND));
                    guides.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 8));
                    String label = layout.sheetLabel(index);
                    if (guides.getFontMetrics().stringWidth(label) > layout.usableWidth)
                        label = "P" + (tile.page + 1) + " R" + (tile.row + 1) + " C" + (tile.column + 1);
                    guides.drawString(label, (float) layout.x, (float) (bottom + 10));
                }
            } finally {
                guides.dispose();
            }
        }
    }

    static void writePdf(Publication design, Layout layout, Path target) throws IOException {
        Path temp = Files.createTempFile(target.toAbsolutePath().getParent(), "tiled-print-", ".pdf");
        try {
            try (PDDocument pdf = new PDDocument(MemoryUsageSetting.setupTempFileOnly())) {
                pdf.setVersion(1.6f);
                var preferences = new PDViewerPreferences(new COSDictionary());
                preferences.setPrintScaling(PDViewerPreferences.PRINT_SCALING.None);
                pdf.getDocumentCatalog().setViewerPreferences(preferences);
                float width = (float) layout.format.getWidth(), height = (float) layout.format.getHeight();
                // A source page, including its photographs, can back every tile in its grid.
                float unit = (float) Math.max(1, Math.ceil(Math.max(layout.width, layout.height) / 14400));
                var renderer = new PublicationRenderer(design);
                PDFormXObject artwork = null;
                int sourcePage = -1;
                for (int index = 0; index < layout.count; index++) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Tiled PDF export cancelled.");
                    Tile tile = layout.tile(index);
                    if (tile.page != sourcePage) {
                        sourcePage = tile.page;
                        var graphics = new PdfBoxGraphics2D(pdf, (float) (layout.width / unit), (float) (layout.height / unit));
                        try {
                            graphics.scale(POINTS_PER_MM / unit, POINTS_PER_MM / unit);
                            renderer.page(graphics, sourcePage, Map.of());
                        } finally {
                            graphics.dispose();
                        }
                        artwork = graphics.getXFormObject();
                    }
                    PDPage page = new PDPage(new PDRectangle(width, height));
                    pdf.addPage(page);
                    try (PDPageContentStream contents = new PDPageContentStream(pdf, page)) {
                        contents.saveGraphicsState();
                        contents.addRect((float) layout.x, (float) (height - layout.y - tile.height),
                                (float) tile.width, (float) tile.height);
                        contents.clip();
                        contents.transform(new Matrix(unit, 0, 0, unit, (float) (layout.x - tile.x),
                                (float) (height - layout.y - layout.height + tile.y)));
                        contents.drawForm(artwork);
                        contents.restoreGraphicsState();
                        if (layout.options.marks || layout.options.labels) {
                            var graphics = new PdfBoxGraphics2D(pdf, width, height);
                            try {
                                Painter.guides(graphics, layout, index);
                            } finally {
                                graphics.dispose();
                            }
                            contents.drawForm(graphics.getXFormObject());
                        }
                    }
                }
                pdf.save(temp.toFile());
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private TiledPosters() {}
}
