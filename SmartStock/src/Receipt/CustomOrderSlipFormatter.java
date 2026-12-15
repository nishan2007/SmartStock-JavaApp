package Receipt;

import utils.CurrencyFormatter;
import managers.CompanyCustomizationManager;

import java.io.ByteArrayOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class CustomOrderSlipFormatter {
    private static final int RECEIPT_WIDTH = 40;
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("MM/dd/yyyy");
    private static final NumberFormat MONEY_FORMAT = CurrencyFormatter.create(Locale.US);

    private CustomOrderSlipFormatter() {
    }

    public static String format40Column(CustomOrderSlipData data,
                                        CompanyCustomizationManager.ReceiptSettings receiptSettings,
                                        CompanyCustomizationManager.CustomOrderSlipSettings slipSettings) {
        StringBuilder builder = new StringBuilder();
        appendCentered(builder, receiptSettings.companyName(), RECEIPT_WIDTH);
        appendCentered(builder, slipSettings.title(), RECEIPT_WIDTH);
        if (!slipSettings.contactLine().isBlank()) {
            appendCentered(builder, slipSettings.contactLine(), RECEIPT_WIDTH);
        }
        if (!slipSettings.emailLine().isBlank()) {
            appendCentered(builder, slipSettings.emailLine(), RECEIPT_WIDTH);
        }
        appendRule(builder);

        appendField(builder, "CUSTOMER", data.customerName());
        if (slipSettings.showCustomerPhone()) {
            appendField(builder, "PHONE", data.customerPhone());
        }
        if (slipSettings.showCustomerAccount()) {
            appendField(builder, "ACCOUNT", data.customerAccountNumber());
        }
        appendField(builder, "DATE", createdDate(data));
        if (slipSettings.showDueDate() && data.dueDate() != null) {
            appendField(builder, "DUE", DATE_FORMAT.format(data.dueDate()));
        }
        if (slipSettings.showOrderNumber()) {
            appendField(builder, "ORDER", data.orderNumber());
        }
        if (slipSettings.showStore()) {
            appendField(builder, "STORE", data.locationName());
        }
        if (slipSettings.showCashier()) {
            appendField(builder, "CASHIER", data.takenByName());
        }
        if (slipSettings.showDevice()) {
            appendField(builder, "DEVICE", data.deviceName());
        }
        appendRule(builder);

        if(data.pricePending())appendField(builder,"PRICING","Price pending");
        builder.append("DETAILS").append('\n');
        if (slipSettings.showLineItems()) {
            int index = 1;
            for (CustomOrderSlipData.PrintLine group : data.printLines()) {
                CustomOrderSlipData.Line line = group.line();
                String item = index++ + ". " + clean(line.itemName());
                if (!clean(line.variantName()).isBlank()) {
                    item += " / " + clean(line.variantName());
                }
                item += group.quantitySuffix();
                if (slipSettings.showPricing() && !data.pricePending()) {
                    item += " " + money(group.total());
                }
                appendWrapped(builder, item, RECEIPT_WIDTH);
                appendWrapped(builder, indent(joinNonBlank(line.details(), line.instructions())), RECEIPT_WIDTH);
            }
        }
        if(data.loyaltySummary()!=null&&!data.loyaltySummary().isBlank())for(String line:data.loyaltySummary().split("\n"))appendWrapped(builder,line,RECEIPT_WIDTH);
        if (!clean(data.orderNotes()).isBlank()) {
            appendWrapped(builder, "Notes: " + clean(data.orderNotes()), RECEIPT_WIDTH);
        }
        appendRule(builder);

        if (slipSettings.showTakenBy()) {
            appendField(builder, "DELIVERED BY", data.takenByName());
            appendField(builder, "RECEIVED BY", "");
        }
        if (slipSettings.showPaymentSummary()) {
            appendField(builder, "PAYMENT", data.storeExpense() ? "Store Expense" : clean(data.paymentMethod()) + " / " + clean(data.paymentStatus()));
            appendPair(builder, data.pricePending()?"DEPOSIT":"AMT", money(data.amountPaid()), "BAL", data.pricePending()?"Pending":money(data.balanceDue()));
            appendField(builder, "TOTAL", data.pricePending()?"Price pending":money(data.totalAmount()));
        }
        if (slipSettings.showPaymentReference() && !clean(data.paymentReference()).isBlank()) {
            appendField(builder, "PAY REF", data.paymentReference());
        }
        if (slipSettings.showTeamMemberSignature()) {
            appendSignature(builder, "TEAM MEMBER SIGNATURE");
        }
        appendRule(builder);
        appendWrapped(builder, slipSettings.footerNote(), RECEIPT_WIDTH);
        if (slipSettings.showCustomerSignature()) {
            appendSignature(builder, "CUSTOMER SIGNATURE");
        }
        builder.append('\n');
        return builder.toString();
    }

    public static byte[] formatEscPos40Column(CustomOrderSlipData data,
                                              CompanyCustomizationManager.ReceiptSettings receiptSettings,
                                              CompanyCustomizationManager.CustomOrderSlipSettings slipSettings) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, 0x1B, 0x40);
        write(out, 0x1B, 0x4D, 0x00);
        write(out, 0x1D, 0x21, 0x00);
        appendEscPosLogo(out, receiptSettings, slipSettings);
        write(out, 0x1B, 0x61, 0x00);
        writeAscii(out, format40Column(data, receiptSettings, slipSettings));
        appendEscPosOrderBarcode(out, data.orderNumber());
        writeAscii(out, "\n\n\n");
        write(out, 0x1D, 0x56, 0x42, 0x00);
        return out.toByteArray();
    }

    private static void appendEscPosOrderBarcode(ByteArrayOutputStream out, String orderNumber) {
        if (!ReceiptBarcodeRenderer.hasScannableText(orderNumber)) return;
        BufferedImage barcode = ReceiptBarcodeRenderer.renderCode128(orderNumber, 360, 72);
        write(out, 0x1B, 0x61, 0x01);
        appendEscPosRaster(out, barcode);
        write(out, 0x1B, 0x61, 0x00);
    }

    private static void appendEscPosLogo(ByteArrayOutputStream out,
                                         CompanyCustomizationManager.ReceiptSettings receiptSettings,
                                         CompanyCustomizationManager.CustomOrderSlipSettings slipSettings) {
        if (slipSettings == null || !slipSettings.showLogo()) return;
        BufferedImage logo = CompanyCustomizationManager.loadCompanyLogo(receiptSettings);
        if (logo == null) return;

        BufferedImage prepared = prepareMonochromeLogo(logo, 384, 160);
        appendEscPosRaster(out, prepared);
    }

    private static void appendEscPosRaster(ByteArrayOutputStream out, BufferedImage prepared) {
        int width = prepared.getWidth();
        int height = prepared.getHeight();
        int bytesPerRow = (width + 7) / 8;
        write(out, 0x1B, 0x61, 0x01);
        write(out, 0x1D, 0x76, 0x30, 0x00,
                bytesPerRow & 0xFF, (bytesPerRow >> 8) & 0xFF,
                height & 0xFF, (height >> 8) & 0xFF);
        for (int y = 0; y < height; y++) {
            for (int xByte = 0; xByte < bytesPerRow; xByte++) {
                int value = 0;
                for (int bit = 0; bit < 8; bit++) {
                    int x = (xByte * 8) + bit;
                    if (x < width && isDark(prepared.getRGB(x, y))) value |= 0x80 >> bit;
                }
                out.write(value);
            }
        }
        writeAscii(out, "\n");
    }

    private static BufferedImage prepareMonochromeLogo(BufferedImage logo, int maxWidth, int maxHeight) {
        double scale = Math.min((double) maxWidth / logo.getWidth(), (double) maxHeight / logo.getHeight());
        scale = Math.min(scale, 1.0);
        int width = Math.max(1, (int) Math.round(logo.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(logo.getHeight() * scale));
        BufferedImage prepared = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = prepared.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.drawImage(logo, 0, 0, width, height, null);
        graphics.dispose();
        return prepared;
    }

    private static boolean isDark(int rgb) {
        Color color = new Color(rgb);
        return ((color.getRed() * 0.299) + (color.getGreen() * 0.587) + (color.getBlue() * 0.114)) < 160;
    }

    private static void appendField(StringBuilder builder, String label, String value) {
        String prefix = label + ": ";
        List<String> lines = wrap(clean(value), RECEIPT_WIDTH - prefix.length());
        if (lines.isEmpty()) {
            builder.append(prefix).append(repeat("_", Math.max(RECEIPT_WIDTH - prefix.length(), 0))).append('\n');
            return;
        }
        builder.append(prefix).append(lines.get(0)).append('\n');
        for (int i = 1; i < lines.size(); i++) {
            builder.append(" ".repeat(Math.min(prefix.length(), RECEIPT_WIDTH))).append(lines.get(i)).append('\n');
        }
    }

    private static void appendPair(StringBuilder builder, String leftLabel, String leftValue, String rightLabel, String rightValue) {
        String left = leftLabel + ": " + clean(leftValue);
        String right = rightLabel + ": " + clean(rightValue);
        int spaces = RECEIPT_WIDTH - left.length() - right.length();
        if (spaces < 1) {
            appendWrapped(builder, left + "  " + right, RECEIPT_WIDTH);
        } else {
            builder.append(left).append(" ".repeat(spaces)).append(right).append('\n');
        }
    }

    private static void appendSignature(StringBuilder builder, String label) {
        appendWrapped(builder, label + ":", RECEIPT_WIDTH);
        builder.append(repeat("_", RECEIPT_WIDTH)).append('\n');
    }

    private static void appendRule(StringBuilder builder) {
        builder.append(repeat("-", RECEIPT_WIDTH)).append('\n');
    }

    private static void appendCentered(StringBuilder builder, String value, int width) {
        String text = trimToWidth(clean(value), width);
        int padding = Math.max((width - text.length()) / 2, 0);
        builder.append(" ".repeat(padding)).append(text).append('\n');
    }

    private static void appendWrapped(StringBuilder builder, String value, int width) {
        for (String line : wrap(value, width)) {
            builder.append(trimToWidth(line, width)).append('\n');
        }
    }

    private static List<String> wrap(String value, int width) {
        List<String> lines = new ArrayList<>();
        String text = clean(value);
        if (text.isBlank() || width <= 0) {
            return lines;
        }
        for (String rawLine : text.split("\\R")) {
            StringBuilder line = new StringBuilder();
            for (String word : rawLine.trim().split("\\s+")) {
                if (word.length() > width) {
                    if (!line.isEmpty()) {
                        lines.add(line.toString());
                        line = new StringBuilder();
                    }
                    for (int i = 0; i < word.length(); i += width) {
                        lines.add(word.substring(i, Math.min(i + width, word.length())));
                    }
                    continue;
                }
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (candidate.length() <= width) {
                    line = new StringBuilder(candidate);
                } else {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                }
            }
            if (!line.isEmpty()) {
                lines.add(line.toString());
            }
        }
        return lines;
    }

    private static String joinNonBlank(String first, String second) {
        String cleanFirst = clean(first);
        String cleanSecond = clean(second);
        if (cleanFirst.isBlank()) {
            return cleanSecond;
        }
        if (cleanSecond.isBlank()) {
            return cleanFirst;
        }
        return cleanFirst + " / " + cleanSecond;
    }

    private static String indent(String value) {
        return clean(value).isBlank() ? "" : "  " + clean(value);
    }

    private static String createdDate(CustomOrderSlipData data) {
        if (data.createdAt() == null) {
            return "";
        }
        return DATE_FORMAT.format(data.createdAt().toLocalDateTime().toLocalDate());
    }

    private static String money(BigDecimal value) {
        return MONEY_FORMAT.format(value == null ? BigDecimal.ZERO : value);
    }

    private static String trimToWidth(String value, int width) {
        String text = clean(value);
        return text.length() <= width ? text : text.substring(0, width);
    }

    private static String repeat(String value, int width) {
        return value.repeat(Math.max(width, 0));
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static void writeAscii(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        out.write(bytes, 0, bytes.length);
    }

    private static void write(ByteArrayOutputStream out, int... values) {
        for (int value : values) {
            out.write(value);
        }
    }
}
