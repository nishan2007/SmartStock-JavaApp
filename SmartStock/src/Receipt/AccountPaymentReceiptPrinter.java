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

public class AccountPaymentReceiptPrinter {
    private AccountPaymentReceiptPrinter() {
    }

    public static void printToPosPrinter(AccountPaymentReceiptData receipt, HardwareSettingsManager.PosPrinter printer,
                                         HardwareSettingsManager.PrintFormat printFormat) throws PrintException {
        HardwareSettingsManager.PrintFormat resolvedFormat = printFormat == null
                ? (printer == null ? HardwareSettingsManager.PrintFormat.RECEIPT_40 : printer.printFormat()) : printFormat;
        if (resolvedFormat == HardwareSettingsManager.PrintFormat.RECEIPT_40) {
            CompanyCustomizationManager.ReceiptSettings settings = CompanyCustomizationManager.loadReceiptSettings();
            if (NativeEscPosTransport.sendIfEnabled(AccountPaymentReceiptFormatter.formatEscPos(receipt, settings)) != null) return;
        }
        if (printer == null) {
            PrintService service = PrintServiceLookup.lookupDefaultPrintService();
            if (service == null) {
                throw new PrintException("No default printer is configured.");
            }
            printToService(receipt, service, resolvedFormat);
            return;
        }

        PrintService service = HardwareSettingsManager.findPrintService(printer.systemName());
        if (service == null) {
            throw new PrintException("Configured printer was not found: " + printer.systemName());
        }
        printToService(receipt, service, resolvedFormat);
    }

    private static void printToService(AccountPaymentReceiptData receipt, PrintService service,
                                       HardwareSettingsManager.PrintFormat printFormat) throws PrintException {
        CompanyCustomizationManager.ReceiptSettings settings = CompanyCustomizationManager.loadReceiptSettings();
        if (printFormat == HardwareSettingsManager.PrintFormat.LETTER) {
            printLetterToService(receipt, service, settings);
            return;
        }

        byte[] bytes = AccountPaymentReceiptFormatter.formatEscPos(receipt, settings);
        DocFlavor flavor = DocFlavor.BYTE_ARRAY.AUTOSENSE;
        Doc doc = new SimpleDoc(bytes, flavor, null);
        DocPrintJob job = service.createPrintJob();
        job.print(doc, null);
    }

    private static void printLetterToService(AccountPaymentReceiptData receipt, PrintService service,
                                             CompanyCustomizationManager.ReceiptSettings settings) throws PrintException {
        PrinterJob job = createLetterPrintJob(receipt, settings);
        try {
            job.setPrintService(service);
            job.print();
        } catch (PrinterException ex) {
            throw new PrintException(ex);
        }
    }

    public static PrinterJob createLetterPrintJob(AccountPaymentReceiptData receipt,
                                                   CompanyCustomizationManager.ReceiptSettings settings) {
        PrinterJob job = PrinterJob.getPrinterJob();
        job.setJobName("Account Payment Receipt");
        job.setPrintable(prepareLetterReceipt(receipt, settings), letterPageFormat());
        return job;
    }

    public static LetterReceipt prepareLetterReceipt(AccountPaymentReceiptData receipt,
                                                      CompanyCustomizationManager.ReceiptSettings settings) {
        String[] lines = AccountPaymentReceiptFormatter.formatLetterText(receipt, settings).split("\\R", -1);
        BufferedImage logo = CompanyCustomizationManager.loadReceiptLogo(settings);
        String barcodeText = settings.accountPaymentReceiptSettings().showBarcode() ? receipt.getPaymentId() : "";
        return new LetterReceipt(lines, logo, barcodeText);
    }

    public static final class LetterReceipt implements Printable {
        private static final Font FONT = new Font(Font.MONOSPACED, Font.PLAIN, 10);
        private final String[] lines;
        private final BufferedImage logo;
        private final String barcodeText;

        private LetterReceipt(String[] lines, BufferedImage logo, String barcodeText) {
            this.lines = lines;
            this.logo = logo;
            this.barcodeText = barcodeText;
        }

        public int pageCount() {
            var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics();
            try {
                graphics.scale(2, 2);
                return LetterReceiptPagination.pageCount(lines.length, (int) letterPageFormat().getImageableHeight(),
                        graphics.getFontMetrics(FONT).getHeight(), letterLogoSpace(logo, 16), barcodeSpace(barcodeText));
            } finally {
                graphics.dispose();
            }
        }

        @Override public int print(Graphics graphics, PageFormat format, int pageIndex) {
            Graphics2D copy = (Graphics2D) graphics.create();
            try {
                return printLetterPage(copy, format, pageIndex, lines, FONT, logo, barcodeText);
            } finally {
                copy.dispose();
            }
        }
    }

    private static int printLetterPage(Graphics graphics, PageFormat pageFormat, int pageIndex, String[] lines,
                                       Font font, BufferedImage logo, String barcodeText) {
        Graphics2D g2 = (Graphics2D) graphics;
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setFont(font);

        int lineHeight = g2.getFontMetrics().getHeight();
        int x = (int) pageFormat.getImageableX();
        int y = (int) pageFormat.getImageableY() + lineHeight;
        int logoSpace = letterLogoSpace(logo, 16);
        LetterReceiptPagination.PageSlice slice = LetterReceiptPagination.slice(
                lines.length, (int) pageFormat.getImageableHeight(), lineHeight,
                logoSpace, barcodeSpace(barcodeText), pageIndex);
        if (slice == null) {
            return Printable.NO_SUCH_PAGE;
        }
        if (pageIndex == 0) {
            drawLetterLogo(g2, pageFormat, logo);
            y += logoSpace;
        }
        int endLine = slice.startLine() + slice.lineCount();
        for (int i = slice.startLine(); i < endLine; i++) {
            g2.drawString(lines[i], x, y);
            y += lineHeight;
        }
        if (slice.lastPage()) {
            drawLetterBarcode(g2, pageFormat, barcodeText, y + 10);
        }
        return Printable.PAGE_EXISTS;
    }

    private static int barcodeSpace(String text) {
        return ReceiptBarcodeRenderer.hasScannableText(text) ? 96 : 0;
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
        return height + 16;
    }

    private static int letterLogoSpace(BufferedImage logo, int bottomGap) {
        if (logo == null) return 0;
        double scale = Math.min(220.0 / logo.getWidth(), 90.0 / logo.getHeight());
        scale = Math.min(scale, 1.0);
        return Math.max((int) Math.round(logo.getHeight() * scale), 1) + bottomGap;
    }

    private static void drawLetterBarcode(Graphics2D graphics, PageFormat pageFormat, String barcodeText, int y) {
        if (!ReceiptBarcodeRenderer.hasScannableText(barcodeText)) {
            return;
        }
        int width = 260;
        int height = 58;
        BufferedImage barcode = ReceiptBarcodeRenderer.renderCode128(barcodeText, width, height);
        int x = (int) (pageFormat.getImageableX() + ((pageFormat.getImageableWidth() - width) / 2));
        ReceiptBarcodeRenderer.drawBarcodeFit(graphics, barcode, x, y, width, height);
        graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
        int textWidth = graphics.getFontMetrics().stringWidth(barcodeText);
        int textX = (int) (pageFormat.getImageableX() + ((pageFormat.getImageableWidth() - textWidth) / 2));
        graphics.drawString(barcodeText, textX, y + height + graphics.getFontMetrics().getAscent() + 4);
    }

    public static PageFormat letterPageFormat() {
        PageFormat pageFormat = new PageFormat();
        Paper paper = new Paper();
        double width = 8.5 * 72.0;
        double height = 11.0 * 72.0;
        double margin = 0.5 * 72.0;
        paper.setSize(width, height);
        paper.setImageableArea(margin, margin, width - (margin * 2), height - (margin * 2));
        pageFormat.setPaper(paper);
        pageFormat.setOrientation(PageFormat.PORTRAIT);
        return pageFormat;
    }
}
