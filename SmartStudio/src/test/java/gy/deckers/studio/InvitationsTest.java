package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.Publication;
import publishing.PublicationRenderer;
import publishing.SheetLayout;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class InvitationsTest {
    @TempDir Path folder;

    @Test void placesFourQuarterSheetInvitationsAndStartsSecondSheetForFifthCopy() throws Exception {
        Publication job = onEdt(() -> BusinessCardsPanel.invitations().printOutput());
        assertPreset(job);
        assertEquals(1, new PublicationRenderer(job).sheets());
        job.print.quantity = 5;
        assertEquals(2, new PublicationRenderer(job).sheets());
    }

    @Test void rendersCutMarksAtTheSharedTrimLines() throws Exception {
        Publication job = onEdt(() -> BusinessCardsPanel.invitations().printOutput());
        // At 254 dpi each millimetre is ten pixels. Sample the two strokes
        // above and to the left of the shared trim intersection.
        var marked = new PublicationRenderer(job).raster(0, 254);
        int centreX = (int) Math.round(job.width * 10);
        int centreY = (int) Math.round(job.height * 10);
        assertTrue(hasCutMark(marked, centreX - 15, centreY));
        assertTrue(hasCutMark(marked, centreX, centreY - 15));

        job.print.cropMarks = false;
        var unmarked = new PublicationRenderer(job).raster(0, 254);
        assertFalse(hasCutMark(unmarked, centreX - 15, centreY));
        assertFalse(hasCutMark(unmarked, centreX, centreY - 15));
    }

    private static boolean hasCutMark(java.awt.image.BufferedImage image, int x, int y) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if ((image.getRGB(x + dx, y + dy) & 0xffffff) != 0xffffff) return true;
            }
        }
        return false;
    }

    @Test void exportsFourCopiesAtActualSizeAndWarnsAboutPrinterMargins() throws Exception {
        Publication job = onEdt(() -> BusinessCardsPanel.invitations().printOutput());
        var artwork = new Publication.Element();
        artwork.type = "RECT";
        artwork.x = 0;
        artwork.y = 0;
        artwork.stroke = "none";
        artwork.width = 25.4;
        artwork.height = 25.4;
        artwork.fill = "#406080";
        job.pages.get(0).objects.add(artwork);

        Path file = folder.resolve("four-invitations.pdf");
        PublicationPdf.write(job, file, 0, new PublicationRenderer(job).sheets() - 1);
        try (var pdf = PDDocument.load(file.toFile())) {
            assertEquals(1, pdf.getNumberOfPages());
            var media = pdf.getPage(0).getMediaBox();
            assertEquals(612, media.getWidth(), .001);
            assertEquals(792, media.getHeight(), .001);
            assertEquals("None", pdf.getDocumentCatalog().getViewerPreferences().getPrintScaling());
            var image = new PDFRenderer(pdf).renderImageWithDPI(0, 72);
            for (int y : new int[]{0, 396}) {
                for (int x : new int[]{0, 306}) {
                    assertEquals(0x406080, image.getRGB(x + 10, y + 10) & 0xffffff);
                    assertEquals(0xffffff, image.getRGB(x + 80, y + 10) & 0xffffff);
                }
            }
        }

        var paper = new Paper();
        paper.setSize(612, 792);
        var format = new PageFormat();
        paper.setImageableArea(0, 0, 612, 792);
        format.setPaper(paper);
        assertTrue(PublicationPrinting.mediaCheck(job, format).warnings().stream()
                .anyMatch(warning -> warning.contains("Trim marks may clip")));
        paper.setImageableArea(18, 18, 576, 756);
        format.setPaper(paper);
        assertTrue(PublicationPrinting.mediaCheck(job, format).warnings().stream()
                .anyMatch(warning -> warning.contains("clip at actual size")));
    }

    @Test void reopensSavedSettingsAndFileNewRestoresThePreset() throws Exception {
        var panel = onEdt(BusinessCardsPanel::invitations);
        Publication saved = onEdt(panel::output);
        saved.title = "Birthday";
        saved.print.quantity = 7;
        saved.print.left = 12.7;
        saved.print.cropMarks = false;
        Path file = folder.resolve("birthday.sspub");
        BusinessCardsPanel.writeTemplate(file, saved, "");

        onEdt(() -> { panel.openDocument(file); return null; });
        waitFor(() -> panel.output().title.equals("Birthday"));
        onEdt(() -> {
            Publication reopened = panel.output();
            assertEquals(7, reopened.print.quantity);
            assertEquals(12.7, reopened.print.left, .001);
            assertFalse(reopened.print.cropMarks);
            find(panel, StudioRibbon.class, ribbon -> true).select("File");
            find(panel, StudioFileView.class, view -> true).show("new");
            return null;
        });
        waitFor(() -> {
            var view = find(panel, StudioFileView.class, item -> true);
            view.refreshStatus();
            var create = find(view, JButton.class, button -> button.getText().equals("Create new…"));
            if (!create.isEnabled()) return false;
            create.doClick(0);
            assertPreset(panel.output());
            return true;
        });
    }

    private static void assertPreset(Publication job) {
        assertEquals("Invitation", job.title);
        assertTrue(job.pages.get(0).objects.isEmpty());
        assertEquals(107.95, job.width, .001);
        assertEquals(139.7, job.height, .001);
        assertEquals(215.9, job.print.width, .001);
        assertEquals(279.4, job.print.height, .001);
        assertEquals(4, job.print.quantity);
        assertTrue(job.print.cropMarks);
        assertFalse(job.print.rotate);
        var layout = SheetLayout.pack(job.width, job.height, job.print);
        assertEquals(4, layout.capacity());
        for (int index = 0; index < layout.capacity(); index++) {
            var slot = layout.placements().get(index);
            assertEquals(index % 2 * job.width, slot.x(), .001);
            assertEquals(index / 2 * job.height, slot.y(), .001);
            assertEquals(job.width, slot.width(), .001);
            assertEquals(job.height, slot.height(), .001);
            assertFalse(slot.rotated());
        }
    }

    private static void waitFor(Callable<Boolean> ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (onEdt(ready)) return;
            Thread.sleep(20);
        }
        fail("The invitation editor did not finish the requested action");
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeLater(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    private static <T extends Component> T find(Component component, Class<T> type, Predicate<T> matches) {
        if (type.isInstance(component)) {
            T result = type.cast(component);
            if (matches.test(result)) return result;
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                T result = find(child, type, matches);
                if (result != null) return result;
            }
        }
        return null;
    }
}
