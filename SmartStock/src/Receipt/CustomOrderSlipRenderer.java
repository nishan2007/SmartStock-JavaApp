package Receipt;

import utils.CurrencyFormatter;
import managers.CompanyCustomizationManager;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class CustomOrderSlipRenderer {
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("MM/dd/yyyy");
    private static final NumberFormat MONEY_FORMAT = CurrencyFormatter.create(Locale.US);

    private CustomOrderSlipRenderer() {
    }

    public static void paintSlip(Graphics2D graphics,
                                 int x,
                                 int y,
                                 int width,
                                 int height,
                                 CustomOrderSlipData data,
                                 CompanyCustomizationManager.ReceiptSettings receiptSettings,
                                 CompanyCustomizationManager.CustomOrderSlipSettings slipSettings,
                                 BufferedImage logo) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(x, y, width, height);
            g.setColor(Color.BLACK);
            g.setStroke(new BasicStroke(1f));
            g.drawRect(x, y, width, height);

            int margin = Math.max(width / 28, 18);
            int left = x + margin;
            int right = x + width - margin;
            int currentY = y + margin;

            int logoWidth = 132;
            int logoHeight = 58;
            if (slipSettings.showLogo() && logo != null) {
                drawImageWithin(g, logo, left, currentY, logoWidth, logoHeight);
            } else {
                g.setFont(new Font("SansSerif", Font.BOLD, 18));
                drawCentered(g, receiptSettings.companyName(), left, currentY + 35, logoWidth);
            }

            int titleX = left + logoWidth + 18;
            g.setFont(new Font("SansSerif", Font.BOLD, 28));
            g.drawString(slipSettings.title(), titleX, currentY + 24);
            g.setFont(new Font("SansSerif", Font.BOLD, 13));
            if (!slipSettings.contactLine().isBlank()) {
                g.drawString(slipSettings.contactLine(), titleX, currentY + 43);
            }
            if (!slipSettings.emailLine().isBlank()) {
                g.drawString(slipSettings.emailLine(), titleX, currentY + 60);
            }
            if (ReceiptBarcodeRenderer.hasScannableText(data.orderNumber())) {
                int barcodeWidth = Math.min(280, right - titleX);
                BufferedImage barcode = ReceiptBarcodeRenderer.renderCode128(
                        data.orderNumber(), barcodeWidth, 50);
                ReceiptBarcodeRenderer.drawBarcodeFit(
                        g, barcode, right - barcodeWidth, currentY + 66, barcodeWidth, 50);
            }
            currentY += 136;

            g.setFont(new Font("SansSerif", Font.BOLD, 12));
            currentY = drawLabelLine(g, left, right, currentY, "CUSTOMER NAME:", data.customerName(), "DATE:", createdDate(data));
            currentY = drawOptionalHeaderFields(g, left, right, currentY, data, slipSettings);

            currentY += 4;
            g.setFont(new Font("SansSerif", Font.BOLD, 12));
            g.drawString("Details:", left, currentY);
            currentY += 8;
            g.setFont(new Font("SansSerif", Font.BOLD, 10));
            List<String> footerLines = wrap(g, slipSettings.footerNote(), right - left);
            List<String> loyaltyLines=new ArrayList<>();if(data.loyaltySummary()!=null)for(String line:data.loyaltySummary().split("\n"))if(!line.isBlank())loyaltyLines.addAll(wrap(g,line,right-left));
            int footerRows = loyaltyLines.size() + (slipSettings.showTakenBy() ? 1 : 0)
                    + (slipSettings.showPaymentSummary() ? (data.hasBalanceDiscount() ? 3 : 2) : 0)
                    + (slipSettings.showPaymentReference() && data.paymentReference() != null && !data.paymentReference().isBlank() ? 1 : 0)
                    + (slipSettings.showTeamMemberSignature() ? 1 : 0)
                    + (slipSettings.showCustomerSignature() ? 1 : 0);
            int footerStart = y + height - 24 - (footerRows * 18) - (footerLines.size() * 12) - 12;
            currentY = drawDetails(g, left, right, currentY, footerStart - 10, data, slipSettings);

            currentY = Math.max(currentY + 8, footerStart);
            for(String line:loyaltyLines){g.drawString(line,left,currentY);currentY+=18;}
            if (slipSettings.showTakenBy()) {
                currentY = drawLabelLine(g, left, right, currentY, "DELIVERED BY:", data.takenByName(), "RECEIVED BY:", "");
            }
            if (slipSettings.showPaymentSummary()) {
                if (data.hasBalanceDiscount())
                    currentY = drawLabelLine(g,left,right,currentY,"DISCOUNT:","-"+money(data.balanceDiscount()),"","");
                String payment = data.storeExpense() ? "Store Expense" : clean(data.paymentMethod()) + " / " + clean(data.paymentStatus());
                currentY = drawLabelLine(g, left, right, currentY, "PAYMENT METHOD:", payment, "BAL:", data.pricePending()?"Pending":money(data.balanceDue()));
                currentY = drawLabelLine(g, left, right, currentY, data.pricePending()?"DEPOSIT:":"AMT:", money(data.amountPaid()), "TOTAL:", data.pricePending()?"Price pending":money(data.totalAmount()));
            }
            if (slipSettings.showPaymentReference() && data.paymentReference() != null && !data.paymentReference().isBlank()) {
                currentY = drawFullLine(g, left, right, currentY, "PAYMENT REF:", data.paymentReference());
            }
            if (slipSettings.showTeamMemberSignature()) {
                currentY = drawFullLine(g, left, right, currentY, "TEAM MEMBER SIGNATURE:", "");
            }

            g.setFont(new Font("SansSerif", Font.BOLD, 10));
            for (String line : footerLines) {
                g.drawString(line, left, currentY + 12);
                currentY += 12;
            }
            if (slipSettings.showCustomerSignature()) {
                drawFullLine(g, left, right, currentY + 24, "CUSTOMER'S SIGNATURE:", "");
            }
        } finally {
            g.dispose();
        }
    }

    private static int drawDetails(Graphics2D g, int left, int right, int y, int maxY, CustomOrderSlipData data, CompanyCustomizationManager.CustomOrderSlipSettings settings) {
        g.setFont(new Font("SansSerif", Font.PLAIN, 11));
        int lineHeight = 15;
        int currentY = y;
        if (settings.showLineItems()) {
            int index = 1;
            for (CustomOrderSlipData.PrintLine group : data.printLines()) {
                CustomOrderSlipData.Line line = group.line();
                StringBuilder text = new StringBuilder().append(index++).append(". ").append(clean(line.itemName()));
                if (line.variantName() != null && !line.variantName().isBlank()) {
                    text.append(" / ").append(line.variantName());
                }
                text.append(group.quantitySuffix());
                if (settings.showPricing() && !data.pricePending()) {
                    text.append(" - ").append(money(group.total()));
                }
                for (String wrapped : wrap(g, text.toString(), right - left)) {
                    if (currentY + lineHeight > maxY) return currentY;
                    currentY = drawRuledText(g, left, right, currentY, wrapped, lineHeight);
                }
                String detailText = joinNonBlank(line.details(), line.instructions());
                for (String wrapped : wrap(g, detailText, right - left - 18)) {
                    if (currentY + lineHeight > maxY) return currentY;
                    currentY = drawRuledText(g, left + 18, right, currentY, wrapped, lineHeight);
                }
            }
        }
        if (data.orderNotes() != null && !data.orderNotes().isBlank()) {
            for (String wrapped : wrap(g, "Notes: " + data.orderNotes(), right - left)) {
                if (currentY + lineHeight > maxY) return currentY;
                currentY = drawRuledText(g, left, right, currentY, wrapped, lineHeight);
            }
        }
        for (int i = 0; i < settings.blankDetailLines() && currentY + lineHeight <= maxY; i++) {
            currentY = drawRuledText(g, left, right, currentY, "", lineHeight);
        }
        return currentY;
    }

    private static int drawOptionalHeaderFields(Graphics2D g, int left, int right, int y, CustomOrderSlipData data, CompanyCustomizationManager.CustomOrderSlipSettings settings) {
        List<String[]> fields = new ArrayList<>();
        if (settings.showCustomerPhone()) {
            fields.add(new String[]{"CONTACT NUMBER:", data.customerPhone()});
        }
        if (settings.showCustomerAccount()) {
            fields.add(new String[]{"ACCOUNT:", data.customerAccountNumber()});
        }
        if (settings.showOrderNumber()) {
            fields.add(new String[]{"ORDER NUMBER:", data.orderNumber()});
        }
        if (settings.showDueDate() && data.dueDate() != null) {
            fields.add(new String[]{"DUE:", DATE_FORMAT.format(data.dueDate())});
        }
        if (settings.showStore()) {
            fields.add(new String[]{"STORE:", data.locationName()});
        }
        if (settings.showCashier()) {
            fields.add(new String[]{"CASHIER:", data.takenByName()});
        }
        if (settings.showDevice()) {
            fields.add(new String[]{"DEVICE:", data.deviceName()});
        }

        int currentY = y;
        for (int i = 0; i < fields.size(); i += 2) {
            String[] leftField = fields.get(i);
            if (i + 1 < fields.size()) {
                String[] rightField = fields.get(i + 1);
                currentY = drawLabelLine(g, left, right, currentY, leftField[0], leftField[1], rightField[0], rightField[1]);
            } else {
                currentY = drawFullLine(g, left, right, currentY, leftField[0], leftField[1]);
            }
        }
        return currentY;
    }

    private static int drawLabelLine(Graphics2D g, int left, int right, int y, String leftLabel, String leftValue, String rightLabel, String rightValue) {
        int mid = left + ((right - left) / 2);
        drawLabeledValue(g, left, mid - 14, y, leftLabel, leftValue);
        drawLabeledValue(g, mid + 14, right, y, rightLabel, rightValue);
        return y + 18;
    }

    private static int drawFullLine(Graphics2D g, int left, int right, int y, String label, String value) {
        drawLabeledValue(g, left, right, y, label, value);
        return y + 18;
    }

    private static void drawLabeledValue(Graphics2D g, int left, int right, int y, String label, String value) {
        if (label == null || label.isBlank()) {
            return;
        }
        g.setFont(new Font("SansSerif", Font.BOLD, 11));
        g.drawString(label, left, y);
        int labelWidth = g.getFontMetrics().stringWidth(label) + 6;
        g.setFont(new Font("SansSerif", Font.PLAIN, 11));
        g.drawString(clean(value), left + labelWidth, y);
        g.drawLine(left + labelWidth, y + 3, right, y + 3);
    }

    private static int drawRuledText(Graphics2D g, int left, int right, int y, String text, int lineHeight) {
        if (text != null && !text.isBlank()) {
            g.drawString(text, left + 2, y);
        }
        g.drawLine(left, y + 3, right, y + 3);
        return y + lineHeight;
    }

    private static void drawCentered(Graphics2D g, String text, int x, int y, int width) {
        FontMetrics fm = g.getFontMetrics();
        g.drawString(text, x + ((width - fm.stringWidth(text)) / 2), y);
    }

    private static void drawImageWithin(Graphics2D g, BufferedImage image, int x, int y, int maxWidth, int maxHeight) {
        double scale = Math.min((double) maxWidth / image.getWidth(), (double) maxHeight / image.getHeight());
        int width = Math.max(1, (int) Math.round(image.getWidth() * Math.min(scale, 1.0)));
        int height = Math.max(1, (int) Math.round(image.getHeight() * Math.min(scale, 1.0)));
        g.drawImage(image, x, y + ((maxHeight - height) / 2), width, height, null);
    }

    private static List<String> wrap(Graphics2D g, String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return lines;
        }
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (g.getFontMetrics().stringWidth(candidate) <= maxWidth || line.isEmpty()) {
                line = new StringBuilder(candidate);
            } else {
                lines.add(line.toString());
                line = new StringBuilder(word);
            }
        }
        if (!line.isEmpty()) {
            lines.add(line.toString());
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

    private static String createdDate(CustomOrderSlipData data) {
        if (data.createdAt() == null) {
            return "";
        }
        return DATE_FORMAT.format(data.createdAt().toLocalDateTime().toLocalDate());
    }

    private static String money(BigDecimal value) {
        return MONEY_FORMAT.format(value == null ? BigDecimal.ZERO : value);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
