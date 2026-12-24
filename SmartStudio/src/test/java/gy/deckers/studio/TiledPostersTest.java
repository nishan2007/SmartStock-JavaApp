package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.Publication;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TiledPostersTest {
    @TempDir Path temp;

    @Test void squareTransferPrintsMirroredAtActualSizeOnTwoLettersOrOneTabloid() throws Exception {
        var source = new Publication();
        source.width = 253.65;
        source.height = 254.92;
        source.sublimationBleed = 3.;
        source.print.width = 215.9;
        source.print.height = 279.4;
        source.mirrorTransfer = true;
        rectangle(source, 0, 0, .5, .5, "#ff0000");
        rectangle(source, source.width / 25.4 - .5, source.height / 25.4 - .5, .5, .5, "#0000ff");
        var job = PublicationPrintOptions.select(source, List.of(0), false, false);
        assertTrue(PublicationPrinting.needsLargerSheet(job));
        var options = new TiledPosters.Options(TiledPosters.printablePages(job), 18, true, false);
        var letter = paper(TiledPosters.Stock.LETTER, false).format(18);
        var layout = new TiledPosters.Layout(job, options, letter);
        assertEquals(2, layout.columns);
        assertEquals(1, layout.rows);
        assertEquals(18, layout.tile(0).width() - layout.tile(1).x(), .001);
        assertEquals(253.65, (layout.tile(1).x() + layout.tile(1).width()) / PublicationPrinting.POINTS_PER_MM, .001);
        var output = temp.resolve("transfer.pdf");
        TiledPosters.writePdf(job, layout, output);
        try (var pdf = PDDocument.load(output.toFile())) {
            assertEquals(2, pdf.getNumberOfPages());
            var renderer = new PDFRenderer(pdf);
            for (int i = 0; i < 2; i++) {
                int x = (int)(layout.x + (i == 0 ? 12 : layout.tile(i).width() - 12));
                int y = (int)(layout.y + (i == 0 ? layout.tile(i).height() - 12 : 12));
                int color = (i == 0 ? Color.BLUE : Color.RED).getRGB();
                assertEquals(color, renderer.renderImageWithDPI(i, 72).getRGB(x, y));
                assertEquals(color, renderSheet(layout.printable(job), letter, i).getRGB(x, y));
            }
        }
        job.print.quantity = 2;
        assertEquals(List.of(0, 0), TiledPosters.printablePages(job));
        job.print.quantity = 1;
        assertTrue(PublicationPrinting.tryTabloid(job));
        new TransferPlacement(job, null).apply(job);
        var large = paper(TiledPosters.Stock.LEDGER, false).format(18);
        PublicationPrinting.mediaCheck(job, large);
        var image = renderSheet(PublicationPrinting.printable(job), large, 0);
        var bounds = PublicationPrinting.requiredArea(job);
        assertEquals(253.65, bounds.getWidth(), .001);
        assertEquals(254.92, bounds.getHeight(), .001);
        assertEquals(Color.RED.getRGB(), image.getRGB((int)(bounds.getMaxX()*PublicationPrinting.POINTS_PER_MM)-12, 30));
        assertEquals(215.9, source.print.width);
        assertThrows(PrinterException.class, () -> PublicationPrinting.mediaCheck(job, letter));
    }

    private static BufferedImage renderSheet(Printable print, PageFormat format, int index) throws Exception {
        var image = new BufferedImage((int)format.getWidth(), (int)format.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            assertEquals(Printable.PAGE_EXISTS, print.print(graphics, format, index));
        } finally { graphics.dispose(); }
        return image;
    }

    @Test void fourFootSquareTilesAtActualSizeOnEachStockAndOrientation() {
        Publication square = BannerDocuments.create(4, 4, "FT");
        var options = new TiledPosters.Options(List.of(0), 18, false, false);
        for (var stock : TiledPosters.Stock.values()) {
            var portrait = paper(stock, false);
            var landscape = paper(stock, true);
            var layout = new TiledPosters.Layout(square, options, portrait.format(18));
            var swapped = new TiledPosters.Layout(square, options, landscape.format(18));
            int[] expected = switch (stock) {
                case LETTER -> new int[]{7, 5};
                case LEGAL -> new int[]{7, 4};
                case LEDGER -> new int[]{5, 3};
                case CUSTOM -> new int[]{10, 6};
            };
            assertEquals(expected[0], layout.columns, stock.toString());
            assertEquals(expected[1], layout.rows, stock.toString());
            assertEquals(layout.rows, swapped.columns);
            assertEquals(layout.columns, swapped.rows);
            assertEquals(layout.rows * layout.columns, layout.count);
            assertEquals(18, layout.tile(0).width() - layout.tile(1).x(), 1e-8);
            assertEquals(18, layout.tile(0).height() - layout.tile(layout.columns).y(), 1e-8);
            var last = layout.tile(layout.count - 1);
            assertEquals(48 * 72, last.x() + last.width(), 1e-8);
            assertEquals(48 * 72, last.y() + last.height(), 1e-8);
            assertEquals(layout.tile(1).x(), layout.trimRight(layout.tile(0)), 1e-8);
        }
    }

    @Test void exactJoinsAndPageOrderSkipReferencePagesWithoutBlankTiles() {
        Publication design = BannerDocuments.create(16, 21, "IN");
        design.pages.add(new Publication.Page());
        design.pages.get(1).reference = true;
        design.pages.add(new Publication.Page());
        var pages = TiledPosters.printablePages(design);
        assertEquals(List.of(0, 2), pages);
        var layout = new TiledPosters.Layout(design, new TiledPosters.Options(pages, 0, false, false),
                paper(TiledPosters.Stock.LETTER, false).format(18));
        assertEquals(2, layout.rows);
        assertEquals(2, layout.columns);
        assertEquals(8, layout.count);
        assertEquals(layout.tile(0).width(), layout.tile(1).x());
        assertEquals(layout.tile(0).height(), layout.tile(2).y());
        assertEquals(0, layout.tile(3).page());
        assertEquals(2, layout.tile(4).page());
        assertEquals(0, layout.tile(4).x());
        assertEquals(0, layout.tile(4).y());
    }

    @Test void printerAndPdfPaintTheSameOverlapAndPartialTilesAtActualSize() throws Exception {
        Publication design = BannerDocuments.create(12, 12, "IN");
        rectangle(design, 0, 0, 12, 12, "#ff0000");
        rectangle(design, 5.55, .9, .35, .5, "#0000ff");
        var format = new TiledPosters.Sheet(TiledPosters.Stock.CUSTOM, 8 * 72, 10 * 72, false).format(72);
        var layout = new TiledPosters.Layout(design, new TiledPosters.Options(List.of(0), 36, false, false), format);
        assertEquals(6, layout.count);
        Path output = temp.resolve("tiled.pdf");
        TiledPosters.writePdf(design, layout, output);

        try (PDDocument pdf = PDDocument.load(output.toFile())) {
            assertEquals(6, pdf.getNumberOfPages());
            assertEquals("None", pdf.getDocumentCatalog().getViewerPreferences().getPrintScaling());
            var render = new PDFRenderer(pdf);
            var printable = layout.printable(design);
            for (int index = 0; index < layout.count; index++) {
                var page = pdf.getPage(index);
                assertEquals(576, page.getMediaBox().getWidth());
                assertEquals(720, page.getMediaBox().getHeight());
                assertTrue(BannerDocumentsTest.images(page.getResources()).isEmpty(), "Vector artwork should stay vector");
                BufferedImage fromPdf = render.renderImageWithDPI(index, 72);
                BufferedImage fromPrinter = new BufferedImage(576, 720, BufferedImage.TYPE_INT_RGB);
                var graphics = fromPrinter.createGraphics();
                try {
                    graphics.setColor(Color.WHITE);
                    graphics.fillRect(0, 0, 576, 720);
                    assertEquals(Printable.PAGE_EXISTS, printable.print(graphics, format, index));
                } finally {
                    graphics.dispose();
                }
                for (int x : new int[]{36, 86, 160, 482, 540})
                    for (int y : new int[]{36, 112, 151, 380, 700})
                        assertEquals(fromPrinter.getRGB(x, y), fromPdf.getRGB(x, y), "Tile " + index + " at " + x + "," + y);
                if (index == 0) assertEquals(Color.BLUE.getRGB(), fromPdf.getRGB(482, 151));
                if (index == 1) assertEquals(Color.BLUE.getRGB(), fromPdf.getRGB(86, 151));
                if (index == 5) {
                    assertEquals(Color.RED.getRGB(), fromPdf.getRGB(86, 151));
                    assertEquals(Color.WHITE.getRGB(), fromPdf.getRGB(160, 151));
                    assertEquals(Color.WHITE.getRGB(), fromPdf.getRGB(86, 420));
                }
            }
        }
    }

    @Test void finalLayoutUsesAsymmetricDriverMarginsAndRejectsMismatchedMedia() throws Exception {
        var letter = paper(TiledPosters.Stock.LETTER, false);
        var page = letter.format(0);
        Paper stock = page.getPaper();
        stock.setImageableArea(20, 30, 551, 720);
        page.setPaper(stock);
        TiledPosterPrinting.requireMedia(letter, page);
        var design = BannerDocuments.create(12, 12, "IN");
        var layout = new TiledPosters.Layout(design,
                new TiledPosters.Options(List.of(0), 0, true, true), page);
        assertEquals(28, layout.x);
        assertEquals(38, layout.y);
        assertEquals(535, layout.usableWidth);
        assertEquals(689, layout.usableHeight);
        assertThrows(PrinterException.class,
                () -> TiledPosterPrinting.requireMedia(letter, paper(TiledPosters.Stock.LEGAL, false).format(0)));
        page.setOrientation(PageFormat.LANDSCAPE);
        assertThrows(PrinterException.class, () -> TiledPosterPrinting.requireMedia(letter, page));
    }

    @Test void landscapePdfPlacesTrimMarksOutsideArtworkAndLabelsTheTile() throws Exception {
        var design = BannerDocuments.create(14, 8, "IN");
        rectangle(design, 0, 0, 14, 8, "#ff0000");
        var layout = new TiledPosters.Layout(design, new TiledPosters.Options(List.of(0), 18, true, true),
                paper(TiledPosters.Stock.LETTER, true).format(18));
        Path output = temp.resolve("landscape.pdf");
        TiledPosters.writePdf(design, layout, output);
        try (PDDocument pdf = PDDocument.load(output.toFile())) {
            assertEquals(layout.count, pdf.getNumberOfPages());
            assertEquals(792, pdf.getPage(0).getMediaBox().getWidth());
            assertEquals(612, pdf.getPage(0).getMediaBox().getHeight());
            var image = new PDFRenderer(pdf).renderImageWithDPI(0, 144);
            int seam = (int) ((layout.x + layout.trimRight(layout.tile(0))) * 2);
            assertEquals(Color.RED.getRGB(), image.getRGB(seam, (int) (layout.y * 2 + 12)));
            assertNotEquals(Color.WHITE.getRGB(), image.getRGB(seam, (int) (layout.y * 2 - 8)));
            assertEquals(Color.WHITE.getRGB(), image.getRGB(seam + 6, (int) (layout.y * 2 - 8)));
        }
    }

    @Test void invalidPaperOverlapAndExcessiveCountsFailBeforeOutput() {
        var design = BannerDocuments.create(4, 4, "FT");
        var letter = paper(TiledPosters.Stock.LETTER, false);
        assertThrows(IllegalArgumentException.class, () -> letter.format(8.5 * 36));
        assertThrows(IllegalArgumentException.class, () -> new TiledPosters.Sheet(TiledPosters.Stock.CUSTOM, 500, 400, false));
        assertThrows(IllegalArgumentException.class, () -> new TiledPosters.Layout(design,
                new TiledPosters.Options(List.of(0), 8 * 72, false, false), letter.format(18)));
        assertThrows(IllegalArgumentException.class, () -> new TiledPosters.Layout(BannerDocuments.create(100, 100, "FT"),
                new TiledPosters.Options(List.of(0), 0, false, false), letter.format(18)));
    }

    private static TiledPosters.Sheet paper(TiledPosters.Stock stock, boolean landscape) {
        double shortEdge = stock == TiledPosters.Stock.CUSTOM ? 6 : stock.shortInches;
        double longEdge = stock == TiledPosters.Stock.CUSTOM ? 10 : stock.longInches;
        return new TiledPosters.Sheet(stock, shortEdge * 72, longEdge * 72, landscape);
    }

    private static void rectangle(Publication design, double x, double y, double width, double height, String fill) {
        var item = new Publication.Element();
        item.type = "RECT";
        item.x = x * 25.4;
        item.y = y * 25.4;
        item.width = width * 25.4;
        item.height = height * 25.4;
        item.fill = fill;
        item.stroke = "none";
        design.pages.get(0).objects.add(item);
    }
}
