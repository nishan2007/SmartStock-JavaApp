package Receipt;

import services.LanApiClient.CustomerOpenBalance;
import utils.CurrencyFormatter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** A statement of open documents, never a proof of payment. */
public final class AccountStatementFormatter {
    private AccountStatementFormatter() { }

    public static String format(String company, String customer, String account,
                                List<CustomerOpenBalance> balances, Instant asOf, ZoneId zone) {
        StringBuilder out = new StringBuilder();
        line(out, company);
        line(out, "UNPAID PURCHASES STATEMENT");
        line(out, "Customer: " + customer);
        line(out, "Account: " + account);
        var date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone);
        line(out, "As of: " + date.format(asOf));
        line(out, "Connected store open balances only.");
        line(out, "Other stores may have additional dues.");
        line(out, "----------------------------------------");
        BigDecimal due = BigDecimal.ZERO;
        int count = 0;
        for (var row : balances) {
            if (row.balanceDue() == null || row.balanceDue().signum() <= 0) continue;
            count++;
            line(out, row.documentType().replace('_', ' ') + ": " + row.documentNumber());
            if (row.delivered()) line(out, "Status: Delivered");
            if (row.createdAtEpochMillis() > 0)
                line(out, "Date: " + date.format(Instant.ofEpochMilli(row.createdAtEpochMillis())));
            line(out, "Total: " + utils.CurrencyFormatter.format(row.total()));
            line(out, "Paid:  " + utils.CurrencyFormatter.format(row.paid()));
            line(out, "Due:   " + utils.CurrencyFormatter.format(row.balanceDue()));
            line(out, "----------------------------------------");
            due = due.add(row.balanceDue());
        }
        if (count == 0) line(out, "No unpaid purchases at this store.");
        line(out, "Open entries: " + count);
        line(out, "TOTAL DUE: " + utils.CurrencyFormatter.format(due));
        line(out, "Statement only. No payment recorded.");
        return out.toString();
    }

    public static String itemized(String company, String customer, String account,
                                  List<CustomerOpenBalance> balances, Instant asOf, ZoneId zone) {
        var out = new StringBuilder();
        var date = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone);
        line(out, company);
        columns(out, "UNPAID PURCHASES", date.format(asOf));
        line(out, customer + " / " + account);
        line(out, "This store only - amounts in GYD");
        columns(out, "Qty x Item", "Amount");
        BigDecimal due = BigDecimal.ZERO;
        int count = 0;
        for (var row : balances) {
            if (row.balanceDue() == null || row.balanceDue().signum() <= 0) continue;
            count++;
            due = due.add(row.balanceDue());
            line(out, "----------------------------------------");
            String purchased = row.createdAtEpochMillis() > 0
                    ? date.format(Instant.ofEpochMilli(row.createdAtEpochMillis())) + "  " : "";
            String type = switch (row.documentType()) {
                case "CUSTOM_ORDER" -> row.delivered() ? "Delivered order " : "Order ";
                case "INVOICE" -> "Invoice ";
                case "SALE" -> "Sale ";
                default -> "";
            };
            line(out, purchased + type + row.documentNumber());
            BigDecimal subtotal = BigDecimal.ZERO;
            for (var item : row.items()) {
                columns(out, item.quantity() + " x " + item.name(), CurrencyFormatter.format(item.amount()));
                subtotal = subtotal.add(item.amount());
                if (item.returnedQty() > 0) line(out, "  Returned: " + item.returnedQty());
                if (item.refunded() != null && item.refunded().signum() > 0) {
                    columns(out, "  Refunded", CurrencyFormatter.format(item.refunded().negate()));
                    subtotal = subtotal.subtract(item.refunded());
                }
            }
            if ("MINUTES".equals(row.documentType())) {
                columns(out, "1 x Phone minutes", CurrencyFormatter.format(row.total()));
            } else if (row.items().isEmpty()) {
                if (!"ACCOUNT".equals(row.documentType())) line(out, "Item details unavailable");
            } else if (row.total().compareTo(subtotal) != 0) {
                columns(out, "Net adjustments", CurrencyFormatter.format(row.total().subtract(subtotal)));
            }
            if (row.paid() != null && row.paid().signum() > 0) {
                columns(out, "Total " + CurrencyFormatter.format(row.total()), "Paid " + CurrencyFormatter.format(row.paid()));
            }
            columns(out, "Due", CurrencyFormatter.format(row.balanceDue()));
        }
        if (count == 0) line(out, "No unpaid purchases at this store.");
        line(out, "========================================");
        columns(out, "TOTAL DUE", CurrencyFormatter.format(due));
        line(out, "Statement only. No payment recorded.");
        return out.toString();
    }

    private static void columns(StringBuilder out, String left, String right) {
        left = left.replaceAll("[\\p{Cntrl}]", " ").strip();
        while (left.length() + right.length() >= 40 && !left.isEmpty()) {
            int end = Math.min(40, left.length());
            if (end < left.length() && left.lastIndexOf(' ', end) > 8) end = left.lastIndexOf(' ', end);
            line(out, left.substring(0, end));
            left = left.substring(end).stripLeading();
        }
        line(out, left + " ".repeat(Math.max(0, 40 - left.length() - right.length())) + right);
    }

    private static void line(StringBuilder out, String value) {
        String clean = (value == null ? "" : value).replaceAll("[\\p{Cntrl}]", " ");
        while (clean.length() > 40) {
            out.append(clean, 0, 40).append('\n');
            clean = clean.substring(40);
        }
        out.append(clean).append('\n');
    }
}
