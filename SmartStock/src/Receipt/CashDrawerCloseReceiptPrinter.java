package Receipt;

import managers.CompanyCustomizationManager;
import managers.HardwareSettingsManager;
import models.CashDrawerSession;
import utils.CurrencyFormatter;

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
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;
import java.math.BigDecimal;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.List;

public final class CashDrawerCloseReceiptPrinter {
    private static final NumberFormat CURRENCY = CurrencyFormatter.create();
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a");

    private CashDrawerCloseReceiptPrinter() {
    }

    public static void print(CashDrawerSession session, BigDecimal cashInHand,
                             BigDecimal floatCash, List<BreakdownLine> breakdown,
                             List<String> cashHandlers,BigDecimal returnedAmount,
                             HardwareSettingsManager.PosPrinter printer)
            throws PrintException {
        HardwareSettingsManager.PrintFormat format = printer == null
                ? HardwareSettingsManager.PrintFormat.RECEIPT_40
                : printer.printFormat();
        CompanyCustomizationManager.ReceiptSettings settings = loadReceiptSettings();
        String text = formatText(session, cashInHand, floatCash, breakdown, cashHandlers, returnedAmount, settings);
        byte[] escPosContent = formatEscPos(text, settings);
        // The receipt destination takes precedence over a saved Windows queue format.
        if (NativeEscPosTransport.sendIfEnabled(escPosContent) != null) return;
        PrintService service = printer == null
                ? PrintServiceLookup.lookupDefaultPrintService()
                : HardwareSettingsManager.findPrintService(printer.systemName());
        if (service == null) {
            throw new PrintException(printer == null
                    ? "No default printer is configured."
                    : "Configured printer was not found: " + printer.systemName());
        }
        if (format == HardwareSettingsManager.PrintFormat.LETTER) {
            printLetter(service, text, settings == null ? null
                    : CompanyCustomizationManager.loadReceiptLogo(settings));
            return;
        }
        DocPrintJob job = service.createPrintJob();
        job.print(new SimpleDoc(escPosContent, DocFlavor.BYTE_ARRAY.AUTOSENSE, null), null);
    }

    static byte[] formatEscPos(String text, CompanyCustomizationManager.ReceiptSettings settings) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        ReceiptPaper.initialize(content);
        content.writeBytes(ReceiptLogoSupport.escPosLogo(settings == null ? null
                : CompanyCustomizationManager.loadReceiptLogo(settings)));
        ReceiptPaper.writeRows(content, text);
        content.writeBytes("\n\n\n\u001dVB\0".getBytes(StandardCharsets.US_ASCII));
        return content.toByteArray();
    }

    public static String formatText(CashDrawerSession session, BigDecimal cashInHand,
                                    BigDecimal floatCash, List<BreakdownLine> breakdown,
                                    List<String> cashHandlers) {
        return formatText(session, cashInHand, floatCash, breakdown, cashHandlers, BigDecimal.ZERO, loadReceiptSettings());
    }

    public static String formatText(CashDrawerSession session,BigDecimal cashInHand,BigDecimal floatCash,
                                    List<BreakdownLine> breakdown,List<String> cashHandlers,BigDecimal returnedAmount){
        return formatText(session,cashInHand,floatCash,breakdown,cashHandlers,returnedAmount,loadReceiptSettings());
    }

    static String formatText(CashDrawerSession session, BigDecimal cashInHand,
                                     BigDecimal floatCash, List<BreakdownLine> breakdown,
                                     List<String> cashHandlers,BigDecimal returnedAmount,
                                     CompanyCustomizationManager.ReceiptSettings settings) {
        String companyName = settings == null ? "SmartStock" : settings.companyName();
        String footerLine = settings == null ? "" : settings.footerLine();
        StringBuilder receipt = new StringBuilder();
        center(receipt, companyName, 40);
        center(receipt, "DRAW CLOSE RECEIPT", 40);
        receipt.append("----------------------------------------\n");
        pair(receipt, "Drawer", session.drawerName());
        pair(receipt, "Session", String.valueOf(session.sessionId()));
        pair(receipt, "Closed", session.closedAt() == null ? "" :
                DATE_TIME.format(session.closedAt().toLocalDateTime()));
        List<String> handlers = cashHandlers == null || cashHandlers.isEmpty()
                ? List.of(session.mainCashierName() == null ? "" : session.mainCashierName())
                : cashHandlers;
        for (int index = 0; index < handlers.size(); index++) {
            pair(receipt, "Cashier " + (index + 1), handlers.get(index));
        }
        pair(receipt, "Balanced By", session.balancedByName());
        receipt.append("----------------------------------------\n");
        receipt.append(String.format("%-7s %10s %10s %10s%n", "$$", "QTY", "FLOAT", "CIH"));
        for (BreakdownLine line : breakdown == null ? List.<BreakdownLine>of() : breakdown) {
            receipt.append(String.format("%-7s %10d %10d %10d%n",
                    money(BigDecimal.valueOf(line.denomination())),
                    line.quantity(), line.floatQuantity(), line.cihQuantity()));
        }
        receipt.append(String.format("%-7s %10s %10s %10s%n", "TOTAL",
                money(session.countedCash()), optionalMoney(floatCash), optionalMoney(cashInHand)));
        receipt.append("----------------------------------------\n");
        pair(receipt, "Set Cash", money(session.openingCash()));
        pair(receipt, "Expected Cash", money(session.expectedCash()));
        pair(receipt, "Total Expected CIH", money(defaultZero(session.expectedCash()).subtract(defaultZero(session.openingCash()))));
        pair(receipt, "Returned Amount", money(returnedAmount));
        pair(receipt, "Counted Cash", money(session.countedCash()));
        pair(receipt, "Variance", money(session.variance()));
        pair(receipt, "CIH", optionalMoney(cashInHand));
        pair(receipt, "Float", optionalMoney(floatCash));
        pair(receipt, "Cash to Remove", money(session.cashToRemove()));
        receipt.append("----------------------------------------\n");
        appendOverseas(receipt, session);
        center(receipt, footerLine, 40);
        return receipt.toString();
    }

    private static void appendOverseas(StringBuilder receipt, CashDrawerSession session) {
        var cash = session.overseasCash();
        if (cash == null || cash.counted() == null) {
            var legacy = legacyOverseas(session.closingReport());
            if (legacy != null) cash = legacy;
        }
        if (cash == null) return;
        center(receipt, "OVERSEAS ORDER CASH", 40);
        pair(receipt, "Expected", optionalMoney(cash.expected()));
        pair(receipt, "Overseas Cash Total", optionalMoney(cash.counted()));
        BigDecimal variance = cash.expected() == null || cash.counted() == null
                ? null : cash.counted().subtract(cash.expected());
        pair(receipt, "Variance", optionalMoney(variance));
        center(receipt, "Store fund - separate from draw", 40);
        if (cash.reason() != null && !cash.reason().isBlank()) {
            String reason = "Reason: " + cash.reason().strip().replaceAll("\\p{Cntrl}", " ");
            for (int i = 0; i < reason.length(); i += 40)
                receipt.append(reason, i, Math.min(reason.length(), i + 40)).append('\n');
        }
        receipt.append("----------------------------------------\n");
    }

    // Older LAN servers returned these amounts only in the saved closing report.
    private static CashDrawerSession.OverseasCash legacyOverseas(String report) {
        if (report == null) return null;
        BigDecimal expected = null, counted = null;
        String reason = null;
        for (String line : report.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String value = line.substring(colon + 1).strip();
            try {
                switch (line.substring(0, colon)) {
                    case "Overseas expected" -> expected = new BigDecimal(value);
                    case "Overseas counted / handed over" -> counted = new BigDecimal(value);
                    case "Overseas reason" -> reason = value;
                }
            } catch (NumberFormatException ignored) {
                // Missing legacy amounts must never be presented as zero.
            }
            if (reason != null) break;
        }
        return expected == null && counted == null ? null : new CashDrawerSession.OverseasCash(expected, counted, reason);
    }

    private static void printLetter(PrintService service, String text, BufferedImage logo) throws PrintException {
        PrinterJob job = PrinterJob.getPrinterJob();
        try {
            job.setPrintService(service);
            String[] lines = text.split("\\R");
            job.setPrintable((Graphics graphics, PageFormat page, int pageIndex) -> {
                graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
                int lineHeight = graphics.getFontMetrics().getHeight();
                int x = (int) page.getImageableX();
                int logoHeight = ReceiptLogoSupport.drawLetterLogo((Graphics2D) graphics, page, logo);
                int perPage = Math.max(1, ((int) page.getImageableHeight() - logoHeight
                        - graphics.getFontMetrics().getDescent()) / lineHeight);
                int start = pageIndex * perPage;
                if (start >= lines.length) return Printable.NO_SUCH_PAGE;
                int y = (int) page.getImageableY() + lineHeight + logoHeight;
                for (int i = start; i < Math.min(start + perPage, lines.length); i++) {
                    graphics.drawString(lines[i], x, y);
                    y += lineHeight;
                }
                return Printable.PAGE_EXISTS;
            });
            job.setJobName("SmartStock Draw Close Receipt");
            job.print();
        } catch (PrinterException ex) {
            throw new PrintException(ex);
        }
    }

    private static CompanyCustomizationManager.ReceiptSettings loadReceiptSettings() {
        try {
            return CompanyCustomizationManager.loadReceiptSettings();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String money(BigDecimal amount) {
        return CURRENCY.format(amount == null ? BigDecimal.ZERO : amount);
    }

    private static String optionalMoney(BigDecimal amount) {
        return amount==null?"Not recorded":money(amount);
    }

    private static BigDecimal defaultZero(BigDecimal amount){return amount==null?BigDecimal.ZERO:amount;}

    private static void center(StringBuilder text, String value, int width) {
        for (String line : (value == null ? "" : value).replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String clean = trim(line, width);
            text.append(" ".repeat(Math.max((width - clean.length()) / 2, 0)))
                    .append(clean).append('\n');
        }
    }

    private static void pair(StringBuilder text, String label, String value) {
        String cleanValue = value == null ? "" : value;
        int available = Math.max(40 - label.length() - 1, 1);
        cleanValue = trim(cleanValue, available);
        text.append(label)
                .append(" ".repeat(Math.max(40 - label.length() - cleanValue.length(), 1)))
                .append(cleanValue).append('\n');
    }

    private static String trim(String value, int width) {
        String clean = value == null ? "" : value.trim();
        return clean.length() <= width ? clean : clean.substring(0, width);
    }

    public record BreakdownLine(int denomination, int quantity,
                                int floatQuantity, int cihQuantity) { }
}
