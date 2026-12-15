package gy.deckers.studio;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.awt.print.PrinterException;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.standard.PageRanges;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import publishing.Publication;

class PrintCheckTest {
    @Test void reportsDuplexBackAndLaterMergeRecordWithoutRevealingItsText() throws Exception {
        var job = new Publication();
        job.print.duplex = true;
        job.pages.add(new Publication.Page());
        var back = new Publication.Element();
        back.text = "{{field}}";
        back.width = 15;
        back.height = 6;
        job.pages.get(1).objects.add(back);
        String privateText = "This is a simulated customer data value that should never appear in Print Check.";
        job.mergeRows.add(Map.of("field", "OK"));
        job.mergeRows.add(Map.of("field", privateText));
        job.mergeRows.add(Map.of("field", privateText));

        var report = PrintCheck.publication(job);
        assertTrue(report.details().stream().anyMatch(s -> s.contains("duplex")));
        assertEquals(1, report.warnings().size(), report.warnings().toString());
        assertTrue(report.warnings().get(0).contains("Page 2, first seen on merge row 2"));
        assertFalse(PrintCheck.summary(report).contains(privateText));
    }

    @Test void reportsTheAppliedMasterAndEffectiveImageResolution() throws Exception {
        var job = new Publication();
        var master = new Publication.Page();
        master.name = "Applied";
        var text = new Publication.Element();
        text.font = "Missing Font For Print Check 7cfab5";
        master.objects.add(text);
        job.masters.add(master);
        job.pages.get(0).master = master.name;
        var picture = picture(job);
        picture.cropWidth = .15;
        job.pages.get(0).objects.add(picture);

        var report = PrintCheck.publication(job);
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("Font substituted")), report.warnings().toString());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("below 150 PPI")), report.warnings().toString());
    }

    @Test void blocksMissingFieldsInvalidCodesAndImpossibleStock() {
        var job = new Publication();
        var text = new Publication.Element();
        text.text = "{{required}}";
        job.pages.get(0).objects.add(text);
        assertThrows(IllegalArgumentException.class, () -> PrintCheck.publication(job));
        text.type = "BARCODE";
        text.barcodeFormat = "EAN_13";
        job.mergeRows.add(Map.of("required", "invalid"));
        assertThrows(IllegalArgumentException.class, () -> PrintCheck.publication(job));
        job.pages.get(0).objects.clear();
        job.print.width = 12;
        assertThrows(IllegalArgumentException.class, () -> PrintCheck.publication(job));
    }

    @Test void reviewsBannerPpiAndSelectedHardwareMargins() throws Exception {
        var job = new Publication();
        job.width = 250;
        job.height = 300;
        job.pages.get(0).objects.add(picture(job));
        var report = BusinessCardsPanel.bannerReport(job, BannerImageResolution.belowTarget(job));
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("300 PPI")));
        assertTrue(BannerPrinting.mediaCheck(job, page(250, 300, 0)).warnings().isEmpty());
        assertFalse(BannerPrinting.mediaCheck(job, page(250, 300, 5)).warnings().isEmpty());
        assertThrows(PrinterException.class, () -> BannerPrinting.mediaCheck(job, page(210, 297, 5)));
    }

    @Test void reportsSublimationTransferDimensionsAndMirrorSetting() throws Exception {
        var job = new Publication();
        job.sublimationBleed = 3.0;
        job.mirrorTransfer = true;
        var report = PrintCheck.publication(job);
        assertTrue(report.details().contains("Finished size " + PrintCheck.size(84, 44)));
        assertTrue(report.details().stream().anyMatch(s -> s.contains("mirrored")));
        assertTrue(report.warnings().isEmpty());
    }

    @Test void reviewsFrozenCutJobAndKeepsItsRegistrationSettings() throws Exception {
        var job = new Publication();
        var settings = new CutJob.Settings();
        var frozen = new CutJob(job, 0, settings);
        settings.vinyl = true;
        var vinyl = new CutJob(job, 0, settings);
        job.pages.get(0).objects.add(picture(job));

        var sheetReport = frozen.printCheck();
        assertTrue(sheetReport.details().stream().anyMatch(s -> s.contains("3 registration targets")));
        assertTrue(sheetReport.warnings().isEmpty());
        assertTrue(vinyl.printCheck().details().stream().anyMatch(s -> s.contains("Cut only")));
        assertThrows(PrinterException.class, () -> CutJobOutput.requireFormat(frozen, page(210, 297, 5)));
    }

    @Test void reviewsEnabledRisoSeparationsAndAuditsSelectedLinkedArtwork() throws Exception {
        var job = new Publication();
        var picture = picture(job);
        picture.cropHeight = .5;
        job.pages.get(0).objects.add(picture);
        var included = new Publication.Element();
        included.text = "OK";
        job.pages.get(0).objects.add(included);
        var selected = LinkedRiso.add(job, 0);
        LinkedRiso.assign(job, 0, List.of(included.id), selected.id);
        LinkedRiso.assign(job, 0, List.of(picture.id), LinkedRiso.EXCLUDED);

        var separation = RisoSeparationDialog.report(job, 2, true);
        assertTrue(separation.details().stream().anyMatch(s -> s.contains("Registration marks")));
        assertFalse(separation.warnings().isEmpty());
        var linked = LinkedRisoOutput.check(LinkedRisoOutput.job(job, 0, List.of(selected.id)));
        assertTrue(linked.warnings().isEmpty(), linked.warnings().toString());
    }

    @Test void reportsOnlySelectedBadgeSidesAndUsesFramedPassportPixels() throws Exception {
        var badge = new BadgeTemplate();
        var slot = new BadgeTemplate.Element();
        slot.type = "PHOTO";
        slot.width = 35;
        slot.height = 45;
        slot.personalPhoto = new BufferedImage(550, 550, BufferedImage.TYPE_INT_RGB);
        var framing = PhotoFraming.initial(slot.personalPhoto);
        slot.photoFraming = framing.positioned(2, 0, 0, 0);
        badge.backElements.add(slot);

        assertTrue(PrintCheck.badge(badge, null, false, false).warnings().isEmpty());
        assertTrue(PrintCheck.badge(badge, null, true, false).warnings().get(0).contains("Back, layer 1"));
        assertTrue(PrintCheck.passport(PassportPhotos.Template.GUYANA, framing, 0).warnings().isEmpty());
        assertFalse(PrintCheck.passport(PassportPhotos.Template.GUYANA, slot.photoFraming, PassportPhotos.BLEED).warnings().isEmpty());
        assertThrows(PrinterException.class, () -> PassportPhotos.placement(PassportPhotos.Template.GUYANA, 0, page(210, 297, 5)));
    }

    @Test void checksImageFitAndPdfMixedMediaUsingSelectedPageRanges() throws Exception {
        var image = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        assertTrue(PrintCheck.image(image).warnings().isEmpty());
        assertFalse(PrintCheck.imageMedia(image, page(210, 297, 5)).warnings().isEmpty());
        try (var pdf = new PDDocument()) {
            var small = new PDPage(new PDRectangle(150, 250));
            var large = new PDPage(PDRectangle.A3);
            large.setRotation(90);
            large.setCropBox(new PDRectangle(720, 1000));
            pdf.addPage(small);
            pdf.addPage(large);
            var report = PrintCheck.pdf(pdf, new int[]{0, 1}, false);
            assertTrue(report.details().stream().anyMatch(s -> s.contains("crop") && s.contains("landscape")));
            assertFalse(report.warnings().isEmpty());
            var settings = new HashPrintRequestAttributeSet();
            assertTrue(PrintCheck.pdfMedia(pdf, page(210, 297, 5), settings).warnings().get(0).contains("Pages 2"));
            settings.add(new PageRanges(1));
            assertTrue(PrintCheck.pdfMedia(pdf, page(210, 297, 5), settings).warnings().isEmpty());
        }
    }

    @Test void warnsWhenArtworkFitsStockButOverlapsTheHardwareMargins() throws Exception {
        var job = new Publication();
        assertTrue(PrintCheck.publication(job).warnings().isEmpty());
        assertTrue(PublicationPrinting.mediaCheck(job, page(210, 297, 0)).warnings().isEmpty());
        assertFalse(PublicationPrinting.mediaCheck(job, page(210, 297, 25)).warnings().isEmpty());
    }

    @Test void reviewChecksInBackgroundAndBackDoesNotApproveOutput() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        var checkedOffEdt = new java.util.concurrent.atomic.AtomicBoolean();
        var observedWarning = new java.util.concurrent.atomic.AtomicBoolean();
        var approved = new java.util.concurrent.atomic.AtomicBoolean();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var owner = new javax.swing.JFrame();
            var panel = new javax.swing.JPanel();
            owner.add(panel);
            owner.pack();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            var timer = new javax.swing.Timer(30, ignored -> {
                for (var window : owner.getOwnedWindows()) {
                    if (!(window instanceof javax.swing.JDialog dialog) || !dialog.isShowing()) continue;
                    var results = find(dialog, javax.swing.JTextArea.class);
                    if (results != null && results.getText().contains("Check the photo")) {
                        observedWarning.set(true);
                        var content = dialog.getContentPane();
                        var actions = (java.awt.Container) ((java.awt.BorderLayout) content.getLayout())
                                .getLayoutComponent(java.awt.BorderLayout.SOUTH);
                        for (var child : actions.getComponents())
                            if (child instanceof javax.swing.JButton button && button.getText().equals("Back"))
                                button.doClick();
                    } else if (System.nanoTime() > deadline) dialog.dispose();
                }
            });
            timer.start();
            try {
                approved.set(PrintCheck.review(panel, "Continue to printer…", () -> {
                    checkedOffEdt.set(!javax.swing.SwingUtilities.isEventDispatchThread());
                    return new PrintCheck.Report(List.of("One sheet"), List.of("Check the photo"));
                }));
            } finally {
                timer.stop();
                owner.dispose();
            }
        });
        assertTrue(checkedOffEdt.get());
        assertTrue(observedWarning.get());
        assertFalse(approved.get());
    }

    private static <T extends java.awt.Component> T find(java.awt.Container container, Class<T> type) {
        for (var child : container.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof java.awt.Container nested) {
                T found = find(nested, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Publication.Element picture(Publication job) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(500, 100, BufferedImage.TYPE_INT_RGB), "png", bytes);
        job.assets.put("art", Base64.getEncoder().encodeToString(bytes.toByteArray()));
        var picture = new Publication.Element();
        picture.type = "IMAGE";
        picture.asset = "art";
        return picture;
    }

    private static PageFormat page(double widthMm, double heightMm, double marginMm) {
        double scale = 72 / 25.4;
        var paper = new Paper();
        paper.setSize(widthMm * scale, heightMm * scale);
        double margin = marginMm * scale;
        paper.setImageableArea(margin, margin, paper.getWidth() - 2 * margin, paper.getHeight() - 2 * margin);
        var format = new PageFormat();
        format.setPaper(paper);
        return format;
    }
}
