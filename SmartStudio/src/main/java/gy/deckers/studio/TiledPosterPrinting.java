package gy.deckers.studio;

import publishing.Publication;

import javax.print.PrintService;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.Media;
import javax.print.attribute.standard.MediaPrintableArea;
import javax.print.attribute.standard.MediaSizeName;
import javax.print.attribute.standard.OrientationRequested;
import javax.print.attribute.standard.PageRanges;
import javax.print.attribute.standard.PrinterResolution;
import javax.print.attribute.standard.Sides;
import javax.swing.JOptionPane;
import java.awt.Component;
import java.awt.geom.Rectangle2D;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;
import java.util.Arrays;

final class TiledPosterPrinting {
    record Job(PrinterJob printer, PrintRequestAttributeSet settings, TiledPosters.Layout layout) {
        void submit(Publication design) throws PrinterException {
            printer.setPageable(BannerPrinting.pages(layout.count, layout.printable(design), layout.format()));
            printer.print(settings);
        }
    }

    static Job setup(Component owner, Publication design, TiledPosterDialog.Selection choice) throws PrinterException {
        var job = PrinterJob.getPrinterJob();
        job.setJobName(design.title + " - Tiled");
        if (PrinterJob.lookupPrintServices().length == 0) throw new PrinterException("No printers are installed.");
        var sheet = choice.sheet();
        boolean custom = sheet.stock() == TiledPosters.Stock.CUSTOM;
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        if (custom && !choosePrinter(owner, job)) return null;
        while (true) {
            var settings = new HashPrintRequestAttributeSet();
            BannerPrinting.configureDialog(settings);
            settings.add(Sides.ONE_SIDED);
            settings.add(sheet.landscape() ? OrientationRequested.LANDSCAPE : OrientationRequested.PORTRAIT);
            PageFormat requested = choice.estimate().format();
            PrintService initial = job.getPrintService();
            if (custom) {
                PageFormat customPage = sheet.format(0);
                requested = job.pageDialog(customPage);
                if (requested == customPage) return null;
            } else {
                settings.add(sheet.stock().media);
            }
            var estimate = choice.estimate();
            Printable placeholder = (graphics, page, index) ->
                    index >= 0 && index < estimate.count ? Printable.PAGE_EXISTS : Printable.NO_SUCH_PAGE;
            job.setPageable(BannerPrinting.pages(estimate.count, placeholder, requested));
            if (!job.printDialog(settings)) return null;
            if (custom && !job.getPrintService().equals(initial)) continue;

            try {
                PageFormat actual = windows ? BannerPrinting.normalizeNativePage(job.defaultPage()) : job.getPageFormat(settings);
                requireMedia(sheet, actual);
                actual = withinPaper(actual);
                var layout = new TiledPosters.Layout(design, choice.options(), actual);
                // The native dialog saw the estimate. Only the approved, final grid defines its page range.
                settings.add(new PageRanges(1, layout.count));
                settings.add(Sides.ONE_SIDED);
                settings.add(switch (actual.getOrientation()) {
                    case PageFormat.LANDSCAPE -> OrientationRequested.LANDSCAPE;
                    case PageFormat.REVERSE_LANDSCAPE -> OrientationRequested.REVERSE_LANDSCAPE;
                    default -> OrientationRequested.PORTRAIT;
                });
                if (windows && custom) {
                    // The active Windows DEVMODE already carries the temporary stock and quality.
                    if (settings.get(Media.class) instanceof MediaSizeName) settings.remove(Media.class);
                    settings.remove(PrinterResolution.class);
                }
                var paper = actual.getPaper();
                settings.add(new MediaPrintableArea((float) (paper.getImageableX() / 72),
                        (float) (paper.getImageableY() / 72), (float) (paper.getImageableWidth() / 72),
                        (float) (paper.getImageableHeight() / 72), MediaPrintableArea.INCH));
                return new Job(job, settings, layout);
            } catch (IllegalArgumentException | PrinterException ex) {
                if (JOptionPane.showOptionDialog(owner, ex.getMessage(), "Tiled print setup",
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null,
                        new Object[]{"Back to printer setup", "Cancel"}, "Back to printer setup") != 0) return null;
            }
        }
    }

    static void requireMedia(TiledPosters.Sheet sheet, PageFormat actual) throws PrinterException {
        var expected = sheet.format(0);
        if (Math.abs(actual.getWidth() - expected.getWidth()) > 2
                || Math.abs(actual.getHeight() - expected.getHeight()) > 2
                || (actual.getOrientation() != PageFormat.PORTRAIT) != sheet.landscape())
            throw new PrinterException("The printer returned different paper or orientation. Select the matching stock in printer setup.");
    }

    private static PageFormat withinPaper(PageFormat format) {
        PageFormat checked = (PageFormat) format.clone();
        var paper = checked.getPaper();
        var bounds = new Rectangle2D.Double(0, 0, paper.getWidth(), paper.getHeight());
        var area = bounds.createIntersection(new Rectangle2D.Double(paper.getImageableX(),
                paper.getImageableY(), paper.getImageableWidth(), paper.getImageableHeight()));
        if (area.isEmpty()) throw new IllegalArgumentException("The driver returned an empty printable area.");
        paper.setImageableArea(area.getX(), area.getY(), area.getWidth(), area.getHeight());
        checked.setPaper(paper);
        return checked;
    }

    private static boolean choosePrinter(Component owner, PrinterJob job) throws PrinterException {
        var printers = PrinterJob.lookupPrintServices();
        var names = Arrays.stream(printers).map(PrintService::getName).toArray(String[]::new);
        if (names.length == 0) throw new PrinterException("No printers are installed.");
        String initial = job.getPrintService() == null ? names[0] : job.getPrintService().getName();
        var selected = JOptionPane.showInputDialog(owner, "Choose the printer for your custom paper:",
                "Tiled print setup", JOptionPane.PLAIN_MESSAGE, null, names, initial);
        if (selected == null) return false;
        for (PrintService printer : printers) {
            if (printer.getName().equals(selected)) {
                job.setPrintService(printer);
                return true;
            }
        }
        throw new PrinterException("The selected printer is no longer available.");
    }

    private TiledPosterPrinting() {}
}
