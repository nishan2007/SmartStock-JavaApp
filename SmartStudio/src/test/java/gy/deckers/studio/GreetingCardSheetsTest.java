package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.Publication;
import publishing.PublicationFiles;
import publishing.PublicationImport;

import javax.print.attribute.standard.OrientationRequested;
import javax.print.attribute.standard.Sides;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class GreetingCardSheetsTest {
    private static final double POINTS = 72 / 25.4;
    private static final List<Color> PANEL_COLORS = List.of(Color.RED, Color.BLUE, Color.GREEN, Color.MAGENTA);

    @TempDir Path temp;

    @Test
    void allFourPresetsUseTheSameLayoutForPreviewPdfAndPrint() throws Exception {
        for (var fold : GreetingCardSheets.Fold.values()) {
            for (var size : GreetingCardSheets.Size.values()) {
                var setup = new GreetingCardSheets.Setup(fold, size);
                var design = GreetingCardSheets.blank(setup);
                for (int i = 0; i < 4; i++) {
                    var marker = new Publication.Element();
                    marker.type = "RECT";
                    marker.fill = String.format("#%06x", PANEL_COLORS.get(i).getRGB() & 0xffffff);
                    marker.stroke = "none";
                    marker.x = marker.y = 5;
                    marker.width = marker.height = 6;
                    design.pages.get(i).objects.add(marker);
                }
                var card = new GreetingCardSheets(design, setup, 0);
                var settings = card.printSettings();
                assertEquals(Sides.TWO_SIDED_SHORT_EDGE, settings.get(Sides.class));
                assertEquals(setup.sideFold() ? OrientationRequested.LANDSCAPE : OrientationRequested.PORTRAIT,
                        settings.get(OrientationRequested.class));
                Path target = temp.resolve(fold.name() + size.name() + ".pdf");
                card.writePdf(target);
                try (PDDocument pdf = PDDocument.load(target.toFile())) {
                    assertEquals(2, pdf.getNumberOfPages());
                    var prefs = pdf.getDocumentCatalog().getViewerPreferences();
                    assertEquals(PDViewerPreferences.DUPLEX.DuplexFlipShortEdge.name(), prefs.getDuplex());
                    assertEquals(PDViewerPreferences.PRINT_SCALING.None.name(), prefs.getPrintScaling());
                    var render = new PDFRenderer(pdf);
                    for (int side = 0; side < 2; side++) {
                        var page = pdf.getPage(side).getMediaBox();
                        assertEquals(setup.sideFold() ? 792 : 612, page.getWidth(), .01);
                        assertEquals(setup.sideFold() ? 612 : 792, page.getHeight(), .01);
                        var preview = raster(setup);
                        var graphics = preview.createGraphics();
                        graphics.scale(POINTS, POINTS);
                        card.paint(graphics, side, true);
                        graphics.dispose();
                        var printed = raster(setup);
                        graphics = printed.createGraphics();
                        assertEquals(Printable.PAGE_EXISTS, card.printable().print(graphics, paper(setup, 0), side));
                        graphics.dispose();
                        var pdfImage = render.renderImageWithDPI(side, 72);
                        for (var image : List.of(preview, printed, pdfImage)) verifyPanelPositions(image, setup, side);
                        double trimX = (setup.sheetWidth() - (setup.sideFold() ? design.width * 2 : design.width)) / 2;
                        double trimY = (setup.sheetHeight() - (setup.sideFold() ? design.height : design.height * 2)) / 2;
                        double creaseX = setup.sideFold() ? setup.sheetWidth() / 2 : trimX + 5;
                        double creaseY = setup.sideFold() ? trimY + 5 : setup.sheetHeight() / 2;
                        assertEquals(Color.WHITE.getRGB(), pixel(printed, creaseX, creaseY));
                        assertEquals(Color.WHITE.getRGB(), pixel(pdfImage, creaseX, creaseY));
                        if (size == GreetingCardSheets.Size.FIVE_BY_SEVEN) {
                            assertTrue(hasInk(pdfImage, trimX - 2, trimY));
                            assertTrue(hasInk(printed, trimX - 2, trimY));
                        }
                    }
                }
            }
        }
    }

    @Test
    void archiveRetainsFoldStockTextAndArtworkWithBlankPanels() throws Exception {
        var setup = new GreetingCardSheets.Setup(GreetingCardSheets.Fold.TOP, GreetingCardSheets.Size.FIVE_BY_SEVEN);
        var design = GreetingCardSheets.blank(setup);
        var text = new Publication.Element();
        text.text = "Happy birthday!";
        design.pages.get(3).objects.add(text);
        PublicationImport.addImage(design, design.pages.get(0),
                new BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB), 5, 5, 20, 20);
        var loaded = PublicationFiles.read(PublicationFiles.archive(design));
        assertEquals(setup, GreetingCardSheets.readSetup(loaded));
        assertEquals("Happy birthday!", loaded.pages.get(3).objects.get(0).text);
        assertTrue(loaded.pages.get(1).objects.isEmpty());
        var asset = loaded.pages.get(0).objects.get(0).asset;
        assertArrayEquals(design.assetBytes(asset), loaded.assetBytes(asset));
    }

    @Test
    void checksPrinterMarginsAndOrientationWithoutShiftingTheSheet() throws Exception {
        var setup = GreetingCardSheets.DEFAULT;
        var card = new GreetingCardSheets(GreetingCardSheets.blank(setup), setup, 0);
        assertTrue(card.checkMedia(paper(setup, 12)).warnings().get(0).contains("clip"));
        assertTrue(card.checkMedia(paper(setup, 0)).warnings().isEmpty());
        var wrongOrientation = paper(setup, 0);
        wrongOrientation.setOrientation(PageFormat.PORTRAIT);
        assertThrows(PrinterException.class, () -> card.checkMedia(wrongOrientation));
        assertThrows(PrinterException.class, () -> card.checkDuplex(null, card.printSettings()));
        var graphics = raster(setup).createGraphics();
        try {
            assertEquals(Printable.NO_SUCH_PAGE, card.printable().print(graphics, paper(setup, 0), 2));
        } finally { graphics.dispose(); }
    }

    @Test
    void chooserOpensGreetingCardsAndWorkspaceStartsWithABlankDraft() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var chosen = new java.util.concurrent.atomic.AtomicReference<String>();
            var chooser = new StudioWorkspaceChooser(chosen::set);
            var tile = find(chooser, JButton.class, button -> GreetingCardsPanel.NAME.equals(button.getText()));
            assertNotNull(tile);
            tile.doClick(0);
            assertEquals(GreetingCardsPanel.NAME, chosen.get());
            var workspace = new GreetingCardsPanel();
            assertTrue(workspace.discard());
        });
    }

    @Test
    void switchingWorkspacesRetainsTheSelectedPanelAndItsArtwork() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            SmartStudio studio = new SmartStudio(false);
            try {
                var entry = find(studio, JButton.class, button -> GreetingCardsPanel.NAME.equals(button.getText()));
                assertNotNull(entry);
                entry.doClick(0);
                var workspace = find(studio, GreetingCardsPanel.class, panel -> true);
                assertNotNull(workspace);
                assertTrue(workspace.isVisible());
                var selector = find(workspace, JComboBox.class, combo -> combo.getItemCount() == 4
                        && "Front".equals(combo.getItemAt(0)));
                assertNotNull(selector);
                selector.setSelectedIndex(1);
                try {
                    workspace.receiveArtwork(new StudioImageFile.Loaded(null,
                            new BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB), "Artwork"));
                } catch (Exception ex) { throw new AssertionError(ex); }
                var backLayers = find(workspace, JList.class, list -> list.getModel().getSize() == 1);
                assertNotNull(backLayers);
                var workspaces = find(studio, JButton.class, button -> "Workspaces".equals(button.getText()));
                assertNotNull(workspaces);
                workspaces.doClick(0);
                assertFalse(workspace.isVisible());
                entry.doClick(0);
                assertTrue(workspace.isVisible());
                assertEquals("Back", selector.getSelectedItem());
                assertEquals(1, backLayers.getModel().getSize());
                selector.setSelectedIndex(0);
                assertEquals(0, backLayers.getModel().getSize());
            } finally {
                studio.dispose();
            }
        });
    }

    private static <T extends Component> T find(Container parent, Class<T> type, Predicate<T> matches) {
        for (Component child : parent.getComponents()) {
            if (type.isInstance(child) && matches.test(type.cast(child))) return type.cast(child);
            if (child instanceof Container nested) {
                T found = find(nested, type, matches);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void verifyPanelPositions(BufferedImage image, GreetingCardSheets.Setup setup, int side) {
        double width = setup.panelWidth(), height = setup.panelHeight();
        double trimX = (setup.sheetWidth() - (setup.sideFold() ? width * 2 : width)) / 2;
        double trimY = (setup.sheetHeight() - (setup.sideFold() ? height : height * 2)) / 2;
        assertEquals(PANEL_COLORS.get(side == 0 ? 0 : 3).getRGB(), pixel(image,
                trimX + (setup.sideFold() ? width : 0) + 8, trimY + (setup.sideFold() ? 0 : height) + 8));
        boolean rotatedBack = side == 0 && !setup.sideFold();
        assertEquals(PANEL_COLORS.get(side == 0 ? 1 : 2).getRGB(), pixel(image,
                trimX + (rotatedBack ? width - 8 : 8), trimY + (rotatedBack ? height - 8 : 8)));
        if (rotatedBack) assertEquals(Color.WHITE.getRGB(), pixel(image, trimX + 8, trimY + 8));
    }

    private static boolean hasInk(BufferedImage image, double x, double y) {
        for (int dy = -1; dy <= 1; dy++) {
            if (pixel(image, x, y + dy / POINTS) != Color.WHITE.getRGB()) return true;
        }
        return false;
    }

    private static int pixel(BufferedImage image, double x, double y) {
        return image.getRGB((int) Math.round(x * POINTS), (int) Math.round(y * POINTS));
    }

    private static BufferedImage raster(GreetingCardSheets.Setup setup) {
        return new BufferedImage((int) Math.round(setup.sheetWidth() * POINTS),
                (int) Math.round(setup.sheetHeight() * POINTS), BufferedImage.TYPE_INT_RGB);
    }

    private static PageFormat paper(GreetingCardSheets.Setup setup, double margin) {
        Paper paper = new Paper();
        paper.setSize(612, 792);
        paper.setImageableArea(margin, margin, 612 - 2 * margin, 792 - 2 * margin);
        PageFormat page = new PageFormat();
        page.setPaper(paper);
        page.setOrientation(setup.sideFold() ? PageFormat.LANDSCAPE : PageFormat.PORTRAIT);
        return page;
    }
}
