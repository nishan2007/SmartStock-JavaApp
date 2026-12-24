package Receipt;

import managers.CompanyCustomizationManager;
import managers.HardwareSettingsManager;

import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;
import javax.swing.SwingUtilities;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;
import java.awt.image.BufferedImage;

public class ReceiptPrinter {
    private ReceiptPrinter() {
    }

    public static void printToDefaultPrinter(ReceiptData receipt) throws PrintException {
        PrintService service = PrintServiceLookup.lookupDefaultPrintService();
        if (service == null) {
            throw new PrintException("No default printer is configured.");
        }

        printToService(receipt, service, HardwareSettingsManager.PrintFormat.RECEIPT_40);
    }

    public static void printToPosPrinter(ReceiptData receipt, HardwareSettingsManager.PosPrinter printer) throws PrintException {
        printToPosPrinter(receipt, printer, false, false);
    }

    public static EpsonReceiptPrintService.PrintResult printToPosPrinter(ReceiptData receipt,
            HardwareSettingsManager.PosPrinter printer, boolean openDrawer, boolean reprint) throws PrintException {
        boolean nativeEthernetEnabled = NativeEscPosTransport.isEnabled();
        if (nativeEthernetEnabled
                || (printer != null && printer.printFormat() == HardwareSettingsManager.PrintFormat.RECEIPT_40)) {
            EpsonReceiptPrintService.PrintResult result = EpsonReceiptPrintService.print(receipt, printer, openDrawer, reprint);
            if (!result.successful()) {
                try {
                    if (!nativeEthernetEnabled
                            && HardwareSettingsManager.getEpsonSettings().printDialogFallback()) {
                        printWithSystemDialog(receipt, reprint);
                        return EpsonReceiptPrintService.PrintResult.queued("Selected in system print dialog");
                    }
                } catch (Exception fallbackFailure) {
                    throw new PrintException(result.message() + " Print dialog fallback failed: " + fallbackFailure.getMessage());
                }
                throw new PrintException(result.message());
            }
            return result;
        }
        printToPosPrinter(receipt, printer,
                printer == null ? HardwareSettingsManager.PrintFormat.RECEIPT_40 : printer.printFormat(), reprint);
        return EpsonReceiptPrintService.PrintResult.queued(printer == null ? "" : printer.systemName());
    }

    public static void printToPosPrinter(ReceiptData receipt, HardwareSettingsManager.PosPrinter printer, HardwareSettingsManager.PrintFormat printFormat) throws PrintException {
        printToPosPrinter(receipt, printer, printFormat, false);
    }

    public static void printToPosPrinter(ReceiptData receipt, HardwareSettingsManager.PosPrinter printer,
                                         HardwareSettingsManager.PrintFormat printFormat,
                                         boolean reprint) throws PrintException {
        try {
            printToPosPrinter(receipt, printer, printFormat, reprint,
                    CompanyCustomizationManager.loadReceiptSettings());
        } catch (RuntimeException ex) {
            throw new PrintException("Could not load receipt settings: " + ex.getMessage(), ex);
        }
    }

    public static void printToPosPrinter(ReceiptData receipt, HardwareSettingsManager.PosPrinter printer,
                                         HardwareSettingsManager.PrintFormat printFormat, boolean reprint,
                                         CompanyCustomizationManager.ReceiptSettings settings) throws PrintException {
        if (settings == null) throw new PrintException("Receipt settings have not loaded. Retry the receipt preview.");
        HardwareSettingsManager.PrintFormat resolvedFormat = printFormat == null
                ? (printer == null ? HardwareSettingsManager.PrintFormat.RECEIPT_40 : printer.printFormat()) : printFormat;
        if (resolvedFormat == HardwareSettingsManager.PrintFormat.RECEIPT_40) {
            byte[] bytes = EpsonReceiptPrintService.composeJob(ReceiptFormatter.formatEscPos(receipt, settings, reprint),
                    loadEpsonSettings(), false);
            if (NativeEscPosTransport.sendIfEnabled(bytes) != null) return;
        }
        if (printer == null) {
            PrintService service = PrintServiceLookup.lookupDefaultPrintService();
            if (service == null) {
                throw new PrintException("No default printer is configured.");
            }
            printToService(receipt, service, resolvedFormat, reprint, settings);
            return;
        }

        PrintService service = HardwareSettingsManager.findPrintService(printer.systemName());
        if (service == null) {
            throw new PrintException("Configured printer was not found: " + printer.systemName());
        }

        printToService(receipt, service, resolvedFormat, reprint, settings);
    }

    private static void printToService(ReceiptData receipt, PrintService service, HardwareSettingsManager.PrintFormat printFormat) throws PrintException {
        printToService(receipt, service, printFormat, false);
    }

    private static void printToService(ReceiptData receipt, PrintService service,
                                       HardwareSettingsManager.PrintFormat printFormat,
                                       boolean reprint) throws PrintException {
        CompanyCustomizationManager.ReceiptSettings settings = CompanyCustomizationManager.loadReceiptSettings();
        printToService(receipt, service, printFormat, reprint, settings);
    }

    private static void printToService(ReceiptData receipt, PrintService service,
                                       HardwareSettingsManager.PrintFormat printFormat, boolean reprint,
                                       CompanyCustomizationManager.ReceiptSettings settings) throws PrintException {
        if (printFormat == HardwareSettingsManager.PrintFormat.LETTER) {
            printLetterToService(receipt, service, settings, reprint);
            return;
        }

        byte[] bytes = EpsonReceiptPrintService.composeJob(ReceiptFormatter.formatEscPos(receipt, settings, reprint),
                loadEpsonSettings(), false);
        DocFlavor flavor = DocFlavor.BYTE_ARRAY.AUTOSENSE;
        Doc doc = new SimpleDoc(bytes, flavor, null);
        DocPrintJob job = service.createPrintJob();
        job.print(doc, null);
    }

    private static HardwareSettingsManager.EpsonSettings loadEpsonSettings() throws PrintException {
        try {
            return HardwareSettingsManager.getEpsonSettings();
        } catch (java.io.IOException ex) {
            throw new PrintException(ex);
        }
    }

    private static void printWithSystemDialog(ReceiptData receipt, boolean reprint) throws Exception {
        final Exception[] failure = new Exception[1];
        Runnable dialogTask = () -> {
            PrinterJob job = PrinterJob.getPrinterJob();
            String prefix = reprint ? "DUPLICATE / REPRINT\n" : "";
            String[] lines = (prefix + ReceiptFormatter.formatText(receipt)).split("\\R", -1);
            Font font = new Font(Font.MONOSPACED, Font.PLAIN, 9);
            Paper paper = new Paper();
            double width = 80.0 / 25.4 * 72.0;
            double height = Math.max((lines.length + 4) * 12.0, 144.0);
            paper.setSize(width, height);
            double left = 6 + ReceiptPaper.LEFT_MARGIN_MM * 72.0 / 25.4;
            paper.setImageableArea(left, 6, width - left - 6, height - 12);
            PageFormat format = new PageFormat();
            format.setPaper(paper);
            job.setPrintable((graphics, pageFormat, pageIndex) -> {
                if (pageIndex > 0) return Printable.NO_SUCH_PAGE;
                Graphics2D roll = (Graphics2D) graphics.create();
                roll.translate(pageFormat.getImageableX(), pageFormat.getImageableY());
                roll.setFont(font);
                int widest = java.util.Arrays.stream(lines).mapToInt(roll.getFontMetrics()::stringWidth).max().orElse(0);
                if (widest > pageFormat.getImageableWidth()) roll.scale(pageFormat.getImageableWidth() / widest, 1);
                int y = roll.getFontMetrics().getAscent();
                for (String line : lines) {
                    roll.drawString(line, 0, y);
                    y += roll.getFontMetrics().getHeight();
                }
                roll.dispose();
                return Printable.PAGE_EXISTS;
            }, format);
            if (!job.printDialog()) {
                failure[0] = new PrinterException("Printing was cancelled.");
                return;
            }
            try { job.print(); } catch (PrinterException ex) { failure[0] = ex; }
        };
        if (SwingUtilities.isEventDispatchThread()) dialogTask.run();
        else SwingUtilities.invokeAndWait(dialogTask);
        if (failure[0] != null) throw failure[0];
    }

    private static void printLetterToService(ReceiptData receipt, PrintService service,
                                             CompanyCustomizationManager.ReceiptSettings settings,
                                             boolean reprint) throws PrintException {
        PrinterJob job = PrinterJob.getPrinterJob();
        try {
            job.setPrintService(service);
        } catch (PrinterException ex) {
            throw new PrintException(ex);
        }

        String prefix = reprint ? "DUPLICATE / REPRINT\n" : "";
        String[] lines = (prefix + ReceiptFormatter.formatLetterText(receipt, settings)).split("\\R", -1);
        Font font = new Font(Font.MONOSPACED, Font.PLAIN, 10);
        BufferedImage logo = CompanyCustomizationManager.loadReceiptLogo(settings);
        job.setPrintable(
                (graphics, pageFormat, pageIndex) -> printLetterPage(graphics, pageFormat, pageIndex, lines, font, logo, receipt),
                createLetterPageFormat(job)
        );

        try {
            job.print();
        } catch (PrinterException ex) {
            throw new PrintException(ex);
        }
    }

    private static int printLetterPage(Graphics graphics, PageFormat pageFormat, int pageIndex, String[] lines, Font font, BufferedImage logo, ReceiptData receipt) {
        Graphics2D g2 = (Graphics2D) graphics;
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setFont(font);

        int lineHeight = g2.getFontMetrics().getHeight();
        int x = (int) pageFormat.getImageableX();
        int y = (int) pageFormat.getImageableY() + lineHeight;
        int logoSpace = letterLogoSpace(logo, 2);
        if (pageIndex == 0) drawLetterLogo(g2, pageFormat, logo);
        int barcodeSpace = ReceiptBarcodeRenderer.hasScannableReceiptNumber(receipt) ? 96 : 0;
        if (pageIndex == 0) y += logoSpace;
        LetterReceiptPagination.PageSlice slice = LetterReceiptPagination.slice(
                lines.length, (int) pageFormat.getImageableHeight(), lineHeight,
                logoSpace, barcodeSpace, pageIndex);
        if (slice == null) {
            return Printable.NO_SUCH_PAGE;
        }
        int endLine = slice.startLine() + slice.lineCount();
        for (int i = slice.startLine(); i < endLine; i++) {
            g2.drawString(lines[i], x, y);
            y += lineHeight;
        }
        if (slice.lastPage()) {
            drawLetterBarcode(g2, pageFormat, receipt, y + 2);
        }

        return Printable.PAGE_EXISTS;
    }

    private static int drawLetterLogo(Graphics2D graphics, PageFormat pageFormat, BufferedImage logo) {
        if (logo == null) {
            return 0;
        }

        int maxWidth = 220;
        int maxHeight = 90;
        double scale = Math.min((double) maxWidth / logo.getWidth(), (double) maxHeight / logo.getHeight());
        scale = Math.min(scale, 1.0);
        int width = Math.max((int) Math.round(logo.getWidth() * scale), 1);
        int height = Math.max((int) Math.round(logo.getHeight() * scale), 1);
        int x = (int) (pageFormat.getImageableX() + ((pageFormat.getImageableWidth() - width) / 2));
        int y = (int) pageFormat.getImageableY();
        graphics.drawImage(logo, x, y, width, height, null);
        return height + 2;
    }

    private static int letterLogoSpace(BufferedImage logo, int bottomGap) {
        if (logo == null) return 0;
        double scale = Math.min(220.0 / logo.getWidth(), 90.0 / logo.getHeight());
        scale = Math.min(scale, 1.0);
        return Math.max((int) Math.round(logo.getHeight() * scale), 1) + bottomGap;
    }

    private static void drawLetterBarcode(Graphics2D graphics, PageFormat pageFormat, ReceiptData receipt, int y) {
        if (!ReceiptBarcodeRenderer.hasScannableReceiptNumber(receipt)) {
            return;
        }
        int width = 260;
        int height = 58;
        BufferedImage barcode = ReceiptBarcodeRenderer.renderCode128(receipt.getReceiptNumber(), width, height);
        int x = (int) (pageFormat.getImageableX() + ((pageFormat.getImageableWidth() - width) / 2));
        ReceiptBarcodeRenderer.drawBarcodeFit(graphics, barcode, x, y, width, height);
        graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
        int textWidth = graphics.getFontMetrics().stringWidth(receipt.getReceiptNumber());
        int textX = (int) (pageFormat.getImageableX() + ((pageFormat.getImageableWidth() - textWidth) / 2));
        graphics.drawString(receipt.getReceiptNumber(), textX, y + height + graphics.getFontMetrics().getAscent() + 4);
    }

    private static PageFormat createLetterPageFormat(PrinterJob job) {
        PageFormat pageFormat = job.defaultPage();
        Paper paper = new Paper();
        double width = 8.5 * 72.0;
        double height = 11.0 * 72.0;
        double margin = 0.5 * 72.0;

        paper.setSize(width, height);
        paper.setImageableArea(
                margin,
                margin,
                width - (margin * 2),
                height - (margin * 2)
        );

        pageFormat.setPaper(paper);
        pageFormat.setOrientation(PageFormat.PORTRAIT);
        return pageFormat;
    }
}
