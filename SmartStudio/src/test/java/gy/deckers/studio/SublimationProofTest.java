package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.Publication;
import publishing.PublicationLargeFiles;
import publishing.SublimationSurface;
import publishing.SublimationSurface.Point;
import publishing.SublimationSurface.View;
import services.LanApiClient.SublimationSetup;
import services.LanApiClient.SublimationTemplate;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SublimationProofTest {
    @TempDir Path directory;
    private static final String ASSET = "a".repeat(64);
    private static final List<Point> RECTANGLE = rect(0, 0, 1, 1);
    private static final List<Point> SAFE = rect(.1, .1, .9, .9);

    @Test void productProofStaysRightReadingAndPortableWhileTransferMirrorsOnce() throws Exception {
        var view = new View("Front", ASSET, 0, 1, List.of(new Point(0, 0), new Point(1, 0)),
                List.of(new Point(0, 1), new Point(1, 1)), rect(.15, 0, .85, 1));
        var surface = new SublimationSurface("face", "Face", SublimationSurface.Kind.SHAPED, 100, 50, 3, true,
                List.of(new Point(0, .25), new Point(.5, 0), new Point(1, .25), new Point(1, 1), new Point(0, 1)),
                rect(.1, .25, .9, .9), List.of(), List.of(view), true);
        var document = document(surface);
        addRedBlock(document, 4, 18, 25, 10);
        document.mirrorTransfer = true;

        var proof = SublimationProof.render(document, 0, Map.of(), view);
        assertTrue(red(proof.getRGB(20, 36)));
        assertEquals(Color.WHITE.getRGB(), proof.getRGB(9, 36));
        assertEquals(Color.WHITE.getRGB(), proof.getRGB(80, 36));

        Path template = directory.resolve("surface.sspub");
        assertFalse(document.copy().sublimationSurface.surface().views().isEmpty());
        PublicationLargeFiles.write(template, document);
        var reopened = PublicationLargeFiles.read(template, directory.resolve("assets"));
        assertEquals(surface, reopened.sublimationSurface.surface());
        assertEquals(42L, reopened.sublimationSurface.variantId());
        assertFalse(reopened.mirrorTransfer);
        assertTrue(red(SublimationProof.render(reopened, 0, Map.of(), view).getRGB(20, 36)));

        Path transfer = directory.resolve("transfer.pdf");
        BannerDocuments.pdf(document, transfer, 0, 0, false, Map.of());
        try (var pdf = PDDocument.load(transfer.toFile())) {
            assertEquals(106 * 72 / 25.4, pdf.getPage(0).getMediaBox().getWidth(), .01);
            var image = new PDFRenderer(pdf).renderImage(0);
            int markerY = image.getHeight() * 2 / 5;
            assertEquals(Color.WHITE.getRGB(), image.getRGB(image.getWidth() / 5, markerY));
            assertTrue(red(image.getRGB(image.getWidth() * 4 / 5, markerY)));
        }
    }

    @Test void taperedSeamViewShowsArtworkFromBothEndsOfTheTransfer() throws Exception {
        var top = List.of(new Point(.18, .1), new Point(.5, .04), new Point(.82, .1));
        var bottom = List.of(new Point(.08, .92), new Point(.5, .96), new Point(.92, .92));
        var front = new View("Front", ASSET, .15, .85, top, bottom, RECTANGLE);
        var seam = new View("Seam", ASSET, .8, 1.2, top, bottom, RECTANGLE);
        var surface = new SublimationSurface("wrap", "Wrap", SublimationSurface.Kind.TAPERED_WRAP, 100, 50, 3, true,
                RECTANGLE, SAFE, List.of(rect(0, 0, .08, 1)), List.of(front, seam), true);
        var document = document(surface);
        addRedBlock(document, 3, 16, 17, 20);
        addRedBlock(document, 86, 16, 17, 20);
        var image = SublimationProof.render(document, 0, Map.of(), seam);
        assertTrue(red(image.getRGB(32, 40)));
        assertTrue(red(image.getRGB(68, 40)));
    }

    private static Publication document(SublimationSurface surface) throws Exception {
        var blank = new BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB);
        var g = blank.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 100, 80);
        g.dispose();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(blank, "PNG", bytes);
        var item = new SublimationTemplate(8, 42L, "Blank", "Variant", "White",
                BigDecimal.valueOf(100), BigDecimal.valueOf(50), "MM");
        return new SublimationSheet(100, 50, 3).document(item,
                new SublimationSetup(3, List.of(surface), Map.of(ASSET, Base64.getEncoder().encodeToString(bytes.toByteArray()))),
                surface);
    }

    private static List<Point> rect(double x, double y, double right, double bottom) {
        return List.of(new Point(x, y), new Point(right, y), new Point(right, bottom), new Point(x, bottom));
    }

    private static void addRedBlock(Publication document, int x, int y, int width, int height) {
        var marker = new Publication.Element();
        marker.type = "RECT";
        marker.x = x;
        marker.y = y;
        marker.width = width;
        marker.height = height;
        marker.fill = "#ff0000";
        document.pages.get(0).objects.add(marker);
    }

    private static boolean red(int rgb) {
        return (rgb >> 16 & 255) > 200 && (rgb >> 8 & 255) < 80 && (rgb & 255) < 80;
    }
}
