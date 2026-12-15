package Receipt;

import utils.CurrencyFormatter;
import utils.SalesDocumentCurrency;
import data.DB;
import managers.ServerCompanyCustomizationRepository;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class ServerQuotationInvoiceDocumentBuilder {
    private static final int WIDTH = 92;
    private static final int ROWS_PER_PAGE = 14;
    private static final NumberFormat MONEY = quotationMoneyFormat();
    private static NumberFormat quotationMoneyFormat() {
        NumberFormat format=NumberFormat.getCurrencyInstance(Locale.US);
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        format.setRoundingMode(java.math.RoundingMode.HALF_UP);
        return format;
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    private ServerQuotationInvoiceDocumentBuilder() {
    }

    public static String buildQuotation(long quotationId) throws SQLException { return buildQuotation(quotationId, false); }

    public static String buildQuotation(long quotationId, boolean compact) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT quotation_number, customer_name, customer_phone, customer_email,
                           status, issue_date, valid_until, quotation_notes,
                           subtotal_amount, discount_amount, vat_amount, vat_rate_percent, vat_mode, total_amount,
                           location_id, location_name, created_by_name, usd_exchange_rate
                    FROM quotations
                    WHERE quotation_id = ?
                    """)) {
                ps.setLong(1, quotationId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("Quotation not found.");
                    }
                    int locationId = documentLocationId(rs);
                    ServerCompanyCustomizationRepository.ReceiptSettings settings =
                            ServerCompanyCustomizationRepository.loadReceiptSettingsForLocation(locationId);
                    String addressLine4 = ServerCompanyCustomizationRepository.loadDocumentAddressLine4ForLocation(locationId);
                    ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings =
                            ServerCompanyCustomizationRepository.loadQuotationInvoicePrintSettingsForLocation(locationId);
                    return buildQuotationHtml(conn, quotationId, rs, settings, addressLine4, printSettings, compact);
                }
            }
        }
    }

    public static String buildInvoice(long invoiceId) throws SQLException { return buildInvoice(invoiceId, false); }

    public static String buildInvoice(long invoiceId, boolean compact) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT invoice_number, quotation_number, customer_name, customer_phone, customer_email,
                           status, invoice_date, invoice_notes, subtotal_amount, discount_amount, vat_amount,
                           total_amount, amount_paid, balance_due, payment_status, vat_rate_percent, vat_mode,
                           payment_method, payment_reference, location_id, location_name, created_by_name, usd_exchange_rate
                    FROM invoices
                    WHERE invoice_id = ?
                    """)) {
                ps.setLong(1, invoiceId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("Sales invoice not found.");
                    }
                    int locationId = documentLocationId(rs);
                    ServerCompanyCustomizationRepository.ReceiptSettings settings =
                            ServerCompanyCustomizationRepository.loadReceiptSettingsForLocation(locationId);
                    String addressLine4 = ServerCompanyCustomizationRepository.loadDocumentAddressLine4ForLocation(locationId);
                    ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings =
                            ServerCompanyCustomizationRepository.loadQuotationInvoicePrintSettingsForLocation(locationId);
                    return buildInvoiceHtml(conn, invoiceId, rs, settings, addressLine4, printSettings, compact);
                }
            }
        }
    }

    private static int tableEnd(String html, int start) {
        var tags = java.util.regex.Pattern.compile("(?i)</?table\\b[^>]*>").matcher(html);
        tags.region(start, html.length());
        int depth = 0;
        while (tags.find()) {
            if (tags.group().startsWith("</")) {
                if (--depth == 0) return tags.end();
            } else depth++;
        }
        throw new IllegalStateException("Unclosed document table.");
    }

    private static String compactDocument(String html, boolean usd) {
        java.util.regex.Pattern grid = java.util.regex.Pattern.compile("<table class='document-grid'");
        java.util.regex.Matcher grids = grid.matcher(html);
        StringBuilder result = new StringBuilder();
        int cursor = 0;
        while (grids.find()) {
            int end = tableEnd(html, grids.start());
            result.append(html, cursor, grids.start());
            String source = html.substring(grids.start(), end);
            java.util.regex.Matcher rows = java.util.regex.Pattern.compile("(?s)<tr class='line-row'>(.*?)</tr>").matcher(source);
            StringBuilder table = new StringBuilder("<table class='compact-items' cellspacing='0' cellpadding='0'><tr>")
                    .append("<th width='46%' style='font-size:8px; padding:3px'>Item Description</th><th width='12%' style='font-size:8px; padding:3px'>Orig. Price</th><th width='9%' style='font-size:8px; padding:3px'>Disc. %</th><th width='5%' style='font-size:8px; padding:3px'>Qty</th><th width='12%' style='font-size:8px; padding:3px'>Price</th><th width='16%' style='font-size:8px; padding:3px'>Ext. Price</th></tr>");
            while (rows.find()) {
                java.util.regex.Matcher cells = java.util.regex.Pattern.compile("(?s)<td[^>]*>(.*?)</td>").matcher(rows.group(1));
                List<String> values = new ArrayList<>();
                while (cells.find()) values.add(cells.group(1));
                if (values.size() != 6) throw new IllegalStateException("Unexpected quotation line layout.");
                BigDecimal quantity = new BigDecimal(values.get(0));
                BigDecimal amount = new BigDecimal(values.get(5).replaceAll("[^0-9.\\-]", ""));
                BigDecimal each = quantity.signum() == 0 ? BigDecimal.ZERO : amount.divide(quantity, 2, java.math.RoundingMode.HALF_UP);
                table.append("<tr><td class='description' style='font-size:9px; padding:1px 3px'>").append(values.get(1))
                        .append("</td><td class='num' style='font-size:8px; padding:1px 3px'>").append(values.get(2))
                        .append("</td><td class='num' style='font-size:8px; padding:1px 3px'>").append(values.get(4))
                        .append("</td><td class='num' style='font-size:8px; padding:1px 3px'>").append(values.get(0))
                        .append("</td><td class='num' style='font-size:8px; padding:1px 3px'>").append(esc(usd ? SalesDocumentCurrency.formatUsd(each) : priceText(each)))
                        .append("</td><td class='num' style='font-size:8px; padding:1px 3px'>").append(values.get(5)).append("</td></tr>");
            }
            table.append("</table>");
            int footer = source.indexOf("<tr class='signature-row'>");
            if (footer >= 0) {
                int firstNote = source.indexOf("<tr><td class='grid-note'");
                int footerStart = firstNote >= 0 && firstNote < footer ? firstNote : footer;
                String tail = source.substring(footerStart, source.lastIndexOf("</table>"));
                // Footer spans remain independent of item column widths.
                table.append("<table class='compact-footer' cellspacing='0' cellpadding='0'>")
                        .append(tail.replaceAll("border-(?:top|left):2px solid #111;?", "")
                                .replace("height:36px", "height:18px")
                                .replace("class='grid-note'", "class='grid-note' align='center'")
                                .replace("padding:6px 8px", "padding:2px 4px")
                                .replace("font-size:10px; vertical-align:middle", "font-size:8px; white-space:nowrap; vertical-align:middle")
                                .replace("font-size:12px; vertical-align:middle", "font-size:9px; white-space:nowrap; vertical-align:middle")
                                .replace("colspan='2' style=' height:36px", "width='53%' colspan='2' style='width:53%; height:36px"))
                        .append("</table>");
            } else {
                int note = source.indexOf("<tr><td class='grid-note'");
                if (note >= 0) table.append("<table>").append(source.substring(note, source.lastIndexOf("</table>"))).append("</table>");
            }
            result.append(table);
            cursor = end;
        }
        result.append(html.substring(cursor));
        return result.toString().replace("</style>", """
                body { background:white; }
                .info { border:0; margin-bottom:18px; }
                .info td { border:0; }
                .compact-items { border:0; }
                .logo { min-height:50px; font-size:28px; }
                .doctype { font-size:15px; }
                .docmeta { font-size:11px; }
                .compact-items th { background:white; font-size:9px; text-align:left; border-bottom:1px solid #111; padding:4px 2px; }
                .compact-items td { font-size:9px; padding:3px 2px; vertical-align:top; }
                .compact-items .num { font-size:9px; }
                .compact-items .description { font-weight:normal; }
                .compact-footer { border-top:1px solid #111; margin-top:0; }
                .compact-footer .total-label { font-size:8px; }
                .compact-footer .total-amount { font-size:9px; }
                .compact-footer .grid-note { font-size:8px; padding:3px; }
                </style>
                """).replace("class='page'", "class='page' data-template='compact'");
    }

    public static String buildDelivery(long deliveryEventId) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT de.invoice_id, de.delivery_number, de.delivery_method, de.receiver_name,
                           de.delivery_notes, de.remaining_balance, de.delivered_by_name, de.created_at,
                           so.invoice_number, so.customer_name, so.customer_phone, so.balance_due, so.location_id,
                           EXISTS(SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id=de.invoice_id AND a.action_type='DELIVERY_CANCELLED' AND a.field_name='cancelled_document_id' AND a.old_value=de.invoice_delivery_event_id::text) AS cancelled
                    FROM invoice_delivery_events de
                    JOIN invoices so ON so.invoice_id = de.invoice_id
                    WHERE de.invoice_delivery_event_id = ?
                    """)) {
                ps.setLong(1, deliveryEventId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("Delivery bill not found.");
                    }
                    int locationId = documentLocationId(rs);
                    ServerCompanyCustomizationRepository.ReceiptSettings settings =
                            ServerCompanyCustomizationRepository.loadReceiptSettingsForLocation(locationId);
                    String addressLine4 = ServerCompanyCustomizationRepository.loadDocumentAddressLine4ForLocation(locationId);
                    ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings =
                            ServerCompanyCustomizationRepository.loadQuotationInvoicePrintSettingsForLocation(locationId);
                    return buildDeliveryHtml(conn, deliveryEventId, rs, settings, addressLine4, printSettings);
                }
            }
        }
    }

    public static String buildSampleQuotation(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                          ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings) {
        return buildSampleQuotation(receiptSettings, printSettings, false);
    }


    public static String buildSampleQuotation(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                          ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings, boolean compact) {
        List<DocumentLine> lines = sampleLines(false);
        return renderPagedDocument(receiptSettings, "", printSettings, printSettings.quotationTitle(), "Q-MAIN-POS1-000123", "06/07/2026",
                new String[][]{{"Quotation #", "Q-MAIN-POS1-000123"}, {"Status", "ISSUED"}, {"Issue Date", "06/07/2026"}, {"Valid Until", "07/07/2026"}},
                "Apex Property Group", "555-0198", "purchasing@apex.example", "Apex Property Group",
                lines, false, printSettings.quotationValidityNote(), null, "GRAND TOTAL", money("729.00"), false, false, null, compact);
    }

    public static String buildSampleInvoice(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                          ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings) {
        return buildSampleInvoice(receiptSettings, printSettings, false);
    }


    public static String buildSampleInvoice(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                          ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings, boolean compact) {
        List<DocumentLine> lines = sampleLines(false);
        return renderPagedDocument(receiptSettings, "", printSettings, printSettings.invoiceTitle(), "INV-MAIN-POS1-000088", "06/07/2026",
                new String[][]{{"Invoice #", "INV-MAIN-POS1-000088"}, {"Quotation #", "Q-MAIN-POS1-000123"}, {"Status", "PARTIALLY_DELIVERED"}, {"Invoice Date", "06/07/2026"}},
                "Apex Property Group", "555-0198", "purchasing@apex.example", "Apex Property Group",
                lines, false, null, invoiceBalanceNote(money("729.00"), BigDecimal.ZERO, "PAID", "CARD", "CARD-4721"),
                "GRAND TOTAL", money("729.00"), false, false, null, compact);
    }

    public static String buildSampleDelivery(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                             ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings) {
        List<DocumentLine> lines = List.of(new DocumentLine(
                12,
                6,
                6,
                "Commercial Filter Set",
                money("42.00"),
                BigDecimal.ZERO,
                money("504.00")
        ));
        return renderPagedDocument(receiptSettings, "", printSettings, printSettings.deliveryTitle(), "DEL-MAIN-POS1-000041", "06/07/2026",
                new String[][]{{"Delivery #", "DEL-MAIN-POS1-000041"}, {"Invoice #", "INV-MAIN-POS1-000088"}, {"Method", "LOCAL_DELIVERY"}, {"Delivered At", "06/07/2026"}},
                "Apex Property Group", "555-0198", "Jordan Lee", "Apex Property Group",
                lines, true, null, null, "REMAINING BALANCE", money("479.00"), true, true, "Jordan Lee", false);
    }

    private static String buildQuotationHtml(Connection conn, long quotationId, ResultSet header,
                                         ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                         String addressLine4,
                                         ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings, boolean compact) throws SQLException {
        List<DocumentLine> lines = quotationLines(conn, quotationId);
        return renderPagedDocument(receiptSettings, addressLine4, printSettings, printSettings.quotationTitle(), header.getString("quotation_number"), date(header, "issue_date"),
                new String[][]{{"Quotation #", header.getString("quotation_number")}, {"Status", header.getString("status")}, {"Issue Date", date(header, "issue_date")}, {"Valid Until", date(header, "valid_until")}},
                header.getString("customer_name"), header.getString("customer_phone"), header.getString("customer_email"), header.getString("customer_name"),
                lines, false, printSettings.quotationValidityNote(), null, "GRAND TOTAL", header.getBigDecimal("total_amount"), false, false, null, compact, header.getBigDecimal("usd_exchange_rate"));
    }

    private static String buildInvoiceHtml(Connection conn, long invoiceId, ResultSet header,
                                         ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                         String addressLine4,
                                         ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings, boolean compact) throws SQLException {
        List<DocumentLine> lines = invoiceLines(conn, invoiceId);
        return renderPagedDocument(receiptSettings, addressLine4, printSettings, printSettings.invoiceTitle(), header.getString("invoice_number"), date(header, "invoice_date"),
                new String[][]{{"Invoice #", header.getString("invoice_number")}, {"Quotation #", header.getString("quotation_number")}, {"Status", header.getString("status")}, {"Invoice Date", date(header, "invoice_date")}},
                header.getString("customer_name"), header.getString("customer_phone"), header.getString("customer_email"), header.getString("customer_name"),
                lines, false, null, invoiceBalanceNote(header.getBigDecimal("amount_paid"), header.getBigDecimal("balance_due"),
                        header.getString("payment_status"), header.getString("payment_method"), header.getString("payment_reference"), header.getBigDecimal("usd_exchange_rate")),
                "GRAND TOTAL", header.getBigDecimal("total_amount"), false, false, null, compact, header.getBigDecimal("usd_exchange_rate"));
    }

    private static String buildDeliveryHtml(Connection conn, long deliveryEventId, ResultSet header,
                                            ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                            String addressLine4,
                                            ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings) throws SQLException {
        List<DocumentLine> lines = deliveryLines(conn, deliveryEventId);
        return renderPagedDocument(receiptSettings, addressLine4, printSettings, (header.getBoolean("cancelled") ? "CANCELLED — " : "") + printSettings.deliveryTitle(), header.getString("delivery_number"), date(header, "created_at"),
                new String[][]{{"Delivery #", header.getString("delivery_number")}, {"Invoice #", header.getString("invoice_number")}, {"Method", header.getString("delivery_method")}, {"Delivered At", date(header, "created_at")}},
                header.getString("customer_name"), header.getString("customer_phone"), header.getString("receiver_name"), header.getString("customer_name"),
                lines, true, null, header.getString("delivery_notes"), "REMAINING BALANCE", header.getBigDecimal("balance_due"),
                true, true, header.getString("receiver_name"), false);
    }

    private static List<DocumentLine> sampleLines(boolean includeDelivery) {
        return List.of(
                new DocumentLine(
                        12,
                        includeDelivery ? 6 : null,
                        includeDelivery ? 6 : null,
                        "Commercial Filter Set",
                        money("42.00"),
                        BigDecimal.ZERO,
                        money("504.00")
                ),
                new DocumentLine(
                        2,
                        includeDelivery ? 0 : null,
                        includeDelivery ? 2 : null,
                        "Installation Kit",
                        money("95.00"),
                        BigDecimal.ZERO,
                        money("190.00")
                )
        );
    }

    private static String renderPagedDocument(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                              String addressLine4,
                                              ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings,
                                              String documentTitle, String documentNumber, String documentDate,
                                              String[][] docFields, String customerName, String customerPhone,
                                              String customerEmailOrReceiver, String billTo,
                                              List<DocumentLine> lines, boolean includeDelivery,
                                              String validityNote, String balanceNote,
                                              String totalLabel, BigDecimal total,
                                              boolean showDeliveredBy, boolean receiverLabel, String receiverName, boolean compact) {
        return renderPagedDocument(receiptSettings, addressLine4, printSettings, documentTitle, documentNumber,
                documentDate, docFields, customerName, customerPhone, customerEmailOrReceiver, billTo, lines,
                includeDelivery, validityNote, balanceNote, totalLabel, total, showDeliveredBy, receiverLabel,
                receiverName, compact, null);
    }

    private static String renderPagedDocument(ServerCompanyCustomizationRepository.ReceiptSettings receiptSettings,
                                              String addressLine4,
                                              ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings printSettings,
                                              String documentTitle, String documentNumber, String documentDate,
                                              String[][] docFields, String customerName, String customerPhone,
                                              String customerEmailOrReceiver, String billTo,
                                              List<DocumentLine> lines, boolean includeDelivery,
                                              String validityNote, String balanceNote, String totalLabel, BigDecimal total,
                                              boolean showDeliveredBy, boolean receiverLabel, String receiverName, boolean compact,
                                              BigDecimal usdExchangeRate) {
        int rowsPerPage = ROWS_PER_PAGE;
        List<List<DocumentLine>> pages = compact ? compactPages(lines) : gridPages(lines);
        int pageCount = pages.size();
        BigDecimal subtotal = includeDelivery ? total : lines.stream().map(DocumentLine::discountedAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal originalTotal = lines.stream().map(DocumentLine::originalTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal usdSubtotal = usdExchangeRate == null ? null : lines.stream()
                .map(line -> SalesDocumentCurrency.toUsd(line.discountedAmount(), usdExchangeRate))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        StringBuilder html = htmlStart();
        for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
            List<DocumentLine> pageLines = pages.get(pageIndex);
            boolean lastPage = pageIndex == pageCount - 1;
            appendPageStart(html);
            if (compact) {
                appendCompactHeader(html, receiptSettings, addressLine4, documentTitle, documentNumber, documentDate,
                        (pageIndex + 1) + " of " + pageCount, customerName, customerPhone, customerEmailOrReceiver, docFields);
            } else {
                appendHtmlHeader(html, receiptSettings, addressLine4, documentTitle, documentNumber, documentDate, (pageIndex + 1) + " of " + pageCount);
                appendDocumentCustomerInfo(html, docFields, customerName, customerPhone, customerEmailOrReceiver);
            }
            appendDocumentGrid(html, billTo, pageLines, includeDelivery, rowsPerPage, lastPage,
                    validityNote, balanceNote, totalLabel, subtotal, printSettings,
                    showDeliveredBy, receiverLabel, receiverName, pageIndex + 2, originalTotal, total, usdSubtotal, usdExchangeRate);
            if (compact && lastPage) appendCompactBarcode(html, documentNumber);
            appendPageEnd(html);
        }
        String document = finishHtml(html);
        return compact ? compactDocument(document, usdExchangeRate != null) : document;
    }

    private static void appendCompactBarcode(StringBuilder html, String documentNumber) {
        String barcode = documentBarcodeHtml(documentNumber)
                .replace("class='document-barcode'", "class='document-barcode' align='center' style='margin-left:0; margin-right:0'")
                .replace("<td bgcolor=", "<td style='height:22px' bgcolor=")
                .replace("class='barcode-caption'", "class='barcode-caption' align='center' style='text-align:center; font-size:8px'");
        html.append("<table cellspacing='0' cellpadding='0'><tr><td width='30%' style='width:30%; padding:0'></td><td width='40%' align='center' style='width:40%; text-align:center; padding:5px 0 0 0'>")
                .append(barcode).append("</td><td width='30%' style='width:30%; padding:0'></td></tr></table>");
    }
    private static List<List<DocumentLine>> gridPages(List<DocumentLine> lines) {
        List<List<DocumentLine>> pages = new ArrayList<>();
        for (int start = 0; start < lines.size(); start += ROWS_PER_PAGE)
            pages.add(lines.subList(start, Math.min(start + ROWS_PER_PAGE, lines.size())));
        return pages.isEmpty() ? List.of(List.of()) : pages;
    }

    static List<List<DocumentLine>> compactPages(List<DocumentLine> lines) {
        List<List<DocumentLine>> pages = new ArrayList<>();
        List<DocumentLine> page = new ArrayList<>();
        int used = 0;
        for (DocumentLine line : lines) {
            int cost = 0;
            for (String part : clean(line.description()).split("\\R", -1))
                cost += Math.max(1, (part.length() + 49) / 50);
            if (!page.isEmpty() && used + cost > 34) {
                pages.add(page);
                page = new ArrayList<>();
                used = 0;
            }
            page.add(line);
            used += cost;
        }
        if (!page.isEmpty()) pages.add(page);
        return pages.isEmpty() ? List.of(List.of()) : pages;
    }

    private static void appendCompactHeader(StringBuilder html,
            ServerCompanyCustomizationRepository.ReceiptSettings settings, String addressLine4,
            String title, String number, String date, String page, String customer, String phone, String email, String[][] fields) {
        html.append("<table cellspacing='0' cellpadding='0'><tr><td width='65%' style='padding:0; vertical-align:top'>");
        if (settings.showLogo() && !settings.logoPath().isBlank()) {
            html.append("<div style='height:48px'><img src='").append(escAttr(imageSrc(settings.logoPath()))).append("' height='44'></div>");
        } else {
            html.append("<div style='font-size:23px; color:#f05a00; font-weight:bold'>").append(esc(settings.companyName())).append("</div>");
        }
        for (String contact : new String[]{settings.addressLine1(), settings.addressLine2(), settings.addressLine3(),
                addressLine4, settings.phoneLine1(), settings.phoneLine2(), settings.emailLine1(), settings.emailLine2()}) {
            if (!clean(contact).isBlank()) html.append("<div style='font-size:8px'>").append(esc(contact)).append("</div>");
        }
        html.append("</td><td width='35%' style='padding:0; vertical-align:top; font-size:9px'><b>Bill To:</b>&nbsp;")
                .append(esc(customer));
        if (!clean(phone).isBlank()) html.append("<br>").append(esc(phone));
        if (!clean(email).isBlank()) html.append("<br>").append(esc(email));
        html.append("</td></tr></table><table cellspacing='0' cellpadding='0'><tr><td style='padding:8px 0 5px 0; font-size:10px'><b>")
                .append(esc(title)).append("</b><br><span style='font-size:8px'># ").append(esc(number))
                .append(" &nbsp; Date: ").append(esc(date)).append(" &nbsp; Page: ").append(esc(page))
                .append("</span>");
        for (String[] field : fields) {
            if (("Valid Until".equals(field[0]) || "Production Due".equals(field[0])
                    || "DRAFT PREVIEW".equals(field[1])
                    || "Quotation #".equals(field[0]) && !field[1].equals(number)) && !clean(field[1]).isBlank())
                html.append("<br><span style='font-size:8px'>").append(esc(field[0])).append(": ").append(esc(field[1])).append("</span>");
        }
        html.append("</td></tr></table>");
    }

    private static String finishHtml(StringBuilder html) {
        return html.append("</body></html>").toString();
    }

    private static List<DocumentLine> quotationLines(Connection conn, long quotationId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT item_name || CASE WHEN COALESCE(line_notes,'')='' THEN '' ELSE E'\n' || line_notes END AS item_name, quantity, 0 AS delivered_now, quantity AS remaining, unit_price, discount_percent, line_total
                FROM quotation_lines
                WHERE quotation_id = ?
                ORDER BY sort_order, quotation_line_id
                """)) {
            ps.setLong(1, quotationId);
            return documentLines(ps, false);
        }
    }

    private static List<DocumentLine> invoiceLines(Connection conn, long invoiceId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT item_name || CASE WHEN COALESCE(line_notes,'')='' THEN '' ELSE E'\n' || line_notes END AS item_name, quantity_invoiced AS quantity, quantity_delivered AS delivered_now,
                       quantity_invoiced - quantity_delivered AS remaining, unit_price, discount_percent, line_total
                FROM invoice_lines
                WHERE invoice_id = ?
                ORDER BY sort_order, invoice_line_id
                """)) {
            ps.setLong(1, invoiceId);
            return documentLines(ps, false);
        }
    }

    private static List<DocumentLine> deliveryLines(Connection conn, long deliveryEventId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT sol.item_name, sol.quantity_invoiced AS quantity, dl.quantity_delivered AS delivered_now,
                       dl.quantity_remaining AS remaining, sol.unit_price, sol.discount_percent, sol.line_total
                FROM invoice_delivery_lines dl
                JOIN invoice_lines sol ON sol.invoice_line_id = dl.invoice_line_id
                WHERE dl.invoice_delivery_event_id = ?
                ORDER BY dl.invoice_delivery_line_id
                """)) {
            ps.setLong(1, deliveryEventId);
            return documentLines(ps, true);
        }
    }

    private static List<DocumentLine> documentLines(PreparedStatement ps, boolean includeDelivery) throws SQLException {
        List<DocumentLine> lines = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                lines.add(new DocumentLine(
                        rs.getInt("quantity"),
                        includeDelivery ? rs.getInt("delivered_now") : null,
                        includeDelivery ? rs.getInt("remaining") : null,
                        rs.getString("item_name"),
                        rs.getBigDecimal("unit_price"),
                        rs.getBigDecimal("discount_percent"),
                        rs.getBigDecimal("line_total")
                ));
            }
        }
        return lines;
    }

    private static StringBuilder htmlStart() {
        return new StringBuilder("""
                <html><head><style>
                @page { size: 8.5in 11in; margin: 0; }
                body { font-family: Arial, sans-serif; margin: 0; background: #f3f4f6; color: #111; }
                .page { width: 100%; height: 100%; margin: 0; padding: 14px; background: white; box-sizing: border-box; display: flex; flex-direction: column; overflow: hidden; page-break-after: always; }
                .page:last-child { page-break-after: auto; }
                .document-body { flex: 1 1 auto; }
                .document-bottom { margin-top: auto; padding-top: 10px; }
                table { border-collapse: collapse; border-spacing: 0; width: 100%; }
                .joined { margin-top: -2px; }
                td, th { border: 0; padding: 4px 5px; font-size: 11px; line-height: 1.15; }
                th { background: #d7d7d7; font-weight: bold; text-align: center; }
                .top td { border: 0; }
                .logo { font-size: 34px; color: #f05a00; font-weight: bold; font-style: italic; text-align: center; min-height: 96px; }
                .logo img { width: 100%; height: auto; max-height: 96px; max-width: 390px; }
                .motto { font-size: 12px; font-weight: bold; font-style: italic; text-align: center; padding-top: 6px; padding-bottom: 4px; line-height: 1.12; }
                .tagline { font-size: 12px; font-weight: bold; font-style: italic; text-align: center; padding-top: 2px; }
                .doctype { font-size: 18px; color: #777; font-weight: bold; text-align: right; line-height: 1.05; }
                .doctype-line { white-space: nowrap; }
                .docmeta { font-size: 13px; font-weight: bold; text-align: right; }
                .header-lower td { border: 0; vertical-align: middle; }
                .document-barcode { margin-left: auto; border: 0; width: auto; }
                .document-barcode td { border: 0; padding: 0; height: 42px; }
                .barcode-caption { font-size: 9px; font-weight: bold; text-align: right; padding-top: 1px; }
                .contact td { border: 0; font-weight: bold; font-size: 11px; padding: 1px 4px; }
                .info, .document-grid { border: 2px solid #111; }
                .info td { font-size: 11px; vertical-align: top; }
                .info-label { font-weight: bold; color: #333; display: inline-block; min-width: 72px; }
                .document-grid { margin-top: 0; table-layout: fixed; }
                .bill-label { width: 15%; background: #d7d7d7; font-weight: bold; }
                .bill-name { font-size: 16px; font-weight: bold; }
                .num { text-align: right; white-space: nowrap; font-size: 8px; }
                .center { text-align: center; }
                .description { font-weight: bold; }
                .line-row td, .blank td { height: 21px; }
                .note { border: 2px solid #111; font-size: 11px; font-weight: bold; font-style: italic; padding: 5px 8px; }
                .joined-note { margin-top: -2px; }
                .grid-note { font-size: 11px; font-weight: bold; font-style: italic; padding: 5px 8px; }
                .signature-row td { height: 36px; vertical-align: bottom; }
                .total-label { font-weight: bold; font-size: 14px; text-align: center; }
                .total-amount { font-weight: bold; font-size: 15px; text-align: right; }
                .signature-label { font-weight: bold; width: 18%; }
                @media print {
                    body { background: white; }
                    .page { margin: 0; }
                }
                </style></head><body>
                """);
    }

    private static void appendPageStart(StringBuilder html) {
        html.append("<div class='page'><div class='document-body'>");
    }

    private static void appendPageEnd(StringBuilder html) {
        html.append("</div></div>");
    }

    private static void appendHtmlHeader(StringBuilder html, ServerCompanyCustomizationRepository.ReceiptSettings settings,
                                         String addressLine4,
                                         String documentTitle, String documentNumber, String date, String page) {
        html.append("<table class='top'><tr><td style='width:70%'>");
        if (settings.showLogo() && !settings.logoPath().isBlank()) {
            html.append("<div class='logo'><img src='").append(escAttr(imageSrc(settings.logoPath()))).append("'></div>");
        } else {
            html.append("<div class='logo'>").append(esc(settings.companyName())).append("</div>");
        }
        html.append("</td><td style='width:30%; vertical-align:top;'>")
                .append("<div class='doctype'>").append(documentTitleHtml(documentTitle)).append("</div>")
                .append("<div class='docmeta'>#&nbsp;&nbsp;").append(esc(documentNumber)).append("</div>")
                .append("<div class='docmeta'>Date:&nbsp;&nbsp;").append(esc(date)).append("</div>")
                .append("<div class='docmeta'>Page:&nbsp;&nbsp;").append(esc(page)).append("</div>")
                .append("</td></tr></table>");
        html.append("<table class='header-lower'><tr><td style='width:70%'>");
        appendMotto(html, settings);
        html.append("</td><td style='width:30%; text-align:right'>")
                .append(documentBarcodeHtml(documentNumber))
                .append("</td></tr></table>");
        appendContactBlock(html, settings, addressLine4);
    }

    private static void appendMotto(StringBuilder html, ServerCompanyCustomizationRepository.ReceiptSettings settings) {
        String motto1 = clean(settings.mottoLine1());
        String motto2 = clean(settings.mottoLine2());
        if (motto1.isBlank() && motto2.isBlank() && !clean(settings.headerLine()).isBlank()) {
            motto1 = settings.headerLine();
        }
        if (motto1.isBlank() && motto2.isBlank()) {
            return;
        }
        html.append("<div class='motto'>");
        if (!motto1.isBlank()) {
            html.append("<div>").append(esc(motto1)).append("</div>");
        }
        if (!motto2.isBlank()) {
            html.append("<div>").append(esc(motto2)).append("</div>");
        }
        html.append("</div>");
    }

    private static String documentTitleHtml(String documentTitle) {
        String title = clean(documentTitle);
        if (title.equalsIgnoreCase("QUOTE / NOT FINAL SALE")) {
            return "<div class='doctype-line'>QUOTE</div><div class='doctype-line'>NOT FINAL SALE</div>";
        }
        return "<div class='doctype-line'>" + esc(title) + "</div>";
    }

    static String documentBarcodeHtml(String documentNumber) {
        String value = clean(documentNumber);
        if (!ReceiptBarcodeRenderer.hasScannableText(value)) return "";
        java.awt.image.BufferedImage barcode = ReceiptBarcodeRenderer.renderCode128(value, 300, 54);
        int y = barcode.getHeight() / 2;
        StringBuilder html = new StringBuilder("<table class='document-barcode' data-barcode-value='")
                .append(escAttr(value)).append("' cellspacing='0' cellpadding='0'><tr>");
        int start = 0;
        int color = barcode.getRGB(0, y);
        for (int x = 1; x <= barcode.getWidth(); x++) {
            int next = x < barcode.getWidth() ? barcode.getRGB(x, y) : Integer.MIN_VALUE;
            if (x == barcode.getWidth() || next != color) {
                String fill = new java.awt.Color(color).getRed() < 128 ? "#000000" : "#ffffff";
                html.append("<td bgcolor='").append(fill).append("' width='")
                        .append(x - start).append("'></td>");
                start = x;
                color = next;
            }
        }
        return html.append("</tr></table><div class='barcode-caption'>")
                .append(esc(value)).append("</div>").toString();
    }

    private static void appendContactBlock(StringBuilder html, ServerCompanyCustomizationRepository.ReceiptSettings settings,
                                           String addressLine4) {
        String address1 = clean(settings.addressLine1());
        String address2 = clean(settings.addressLine2());
        String address3 = clean(settings.addressLine3());
        String address4 = clean(addressLine4);
        String phone1 = clean(settings.phoneLine1());
        String phone2 = clean(settings.phoneLine2());
        String email1 = clean(settings.emailLine1());
        String email2 = clean(settings.emailLine2());
        html.append("<table class='contact'>")
                .append("<tr><td>").append(esc(address1)).append("</td><td>").append(esc(phone1)).append("</td><td>").append(esc(email1)).append("</td></tr>")
                .append("<tr><td>").append(esc(address2)).append("</td><td>").append(esc(phone2)).append("</td><td>").append(esc(email2)).append("</td></tr>")
                .append("<tr><td>").append(esc(address3)).append("</td><td></td><td></td></tr>");
        if (!address4.isBlank()) {
            html.append("<tr><td>").append(esc(address4)).append("</td><td></td><td></td></tr>");
        }
        html.append("</table>");
    }

    private static void appendBillTo(StringBuilder html, String customerName) {
        html.append("<table class='joined'><tr><td class='bill-label'>BILL TO:</td><td class='bill-name'>")
                .append(esc(customerName))
                .append("</td></tr></table>");
    }

    private static void appendDocumentCustomerInfo(StringBuilder html, String[][] docFields,
                                                   String customerName, String customerPhone, String customerEmailOrReceiver) {
        html.append("<table class='info'><tr><td width='50%' valign='top' align='left' style='width:50%'>");
        for (String[] field : docFields) {
            if (!clean(field[1]).isBlank()) {
                html.append("<div><span class='info-label'>").append(esc(field[0])).append(":</span> ")
                        .append(esc(field[1])).append("</div>");
            }
        }
        html.append("</td><td width='50%' valign='top' align='left' style='width:50%; border-left:2px solid #111'>")
                .append("<div><span class='info-label'>Bill To:</span> ").append(esc(customerName)).append("</div>");
        if (!clean(customerPhone).isBlank()) {
            html.append("<div><span class='info-label'>Phone:</span> ").append(esc(customerPhone)).append("</div>");
        }
        if (!clean(customerEmailOrReceiver).isBlank()) {
            html.append("<div><span class='info-label'>Email/Receiver:</span> ").append(esc(customerEmailOrReceiver)).append("</div>");
        }
        html.append("</td></tr></table>");
    }

    private static void appendLineTable(StringBuilder html, List<DocumentLine> lines, boolean includeDelivery, int rowsPerPage) {
        int quantityWidth = includeDelivery ? 10 : 4;
        int unitPriceWidth = includeDelivery ? 8 : 12;
        html.append("<table class='joined'><tr><th width='").append(quantityWidth).append("%' style='width:").append(quantityWidth).append("%'>QTY</th>");
        if (includeDelivery) {
            html.append("<th width='10%' style='width:10%'>DLVD</th><th width='10%' style='width:10%'>DUE</th>");
        }
        html.append("<th>DESCRIPTION</th>");
        if (!includeDelivery) {
            html.append("<th width='").append(unitPriceWidth).append("%' style='width:").append(unitPriceWidth).append("%; font-size:8px'>U/PRICE</th>")
                    .append("<th width='14%' style='width:14%; font-size:8px; border-top:2px solid #111; border-left:2px solid #111'>ORIG. TOTAL</th>")
                    .append("<th width='7%' style='width:7%; font-size:8px'>DISC. %</th>")
                    .append("<th width='11%' style='width:11%'>AMOUNT</th>");
        }
        html.append("</tr>");
        int rows = 0;
        for (DocumentLine line : lines) {
            rows++;
            html.append("<tr class='line-row'><td class='center'>").append(line.quantity()).append("</td>");
            if (includeDelivery) {
                html.append("<td class='center'>").append(line.deliveredNow() == null ? "" : line.deliveredNow()).append("</td>")
                        .append("<td class='center'>").append(line.remaining() == null ? "" : line.remaining()).append("</td>");
            }
            html.append("<td class='description'>").append(descriptionHtml(line.description())).append("</td>");
            if (!includeDelivery) {
                html.append("<td class='num'>").append(esc(priceText(line.unitPrice()))).append("</td>")
                        .append("<td class='num'>").append(esc(priceText(line.originalTotal()))).append("</td><td class='num' style='font-size:8px; padding:4px 1px; border-top:2px solid #111; border-left:2px solid #111'>").append(esc(percentText(line.discountPercent()))).append("</td>")
                        .append("<td class='num'>").append(esc(money(line.discountedAmount()))).append("</td>");
            }
            html.append("</tr>");
        }
        int blankRows = Math.max(rowsPerPage - rows, 0);
        int columns = includeDelivery ? 4 : 6;
        for (int i = 0; i < blankRows; i++) {
            html.append("<tr class='blank'>");
            for (int c = 0; c < columns; c++) {
                html.append("<td>&nbsp;</td>");
            }
            html.append("</tr>");
        }
        html.append("</table>");
    }

    private static void appendDocumentGrid(StringBuilder html, String billTo, List<DocumentLine> lines, boolean includeDelivery,
                                           int rowsPerPage, boolean lastPage, String validityNote, String balanceNote,
                                           String totalLabel, BigDecimal total,
                                           ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings settings,
                                           boolean showDeliveredBy, boolean receiverLabel, String receiverName,
                                           int nextPage, BigDecimal originalTotal, BigDecimal payableTotal, BigDecimal usdSubtotal,
                                           BigDecimal usdExchangeRate) {
        int columns = includeDelivery ? 4 : 6;
        int quantityWidth = includeDelivery ? 10 : 4;
        int unitPriceWidth = includeDelivery ? 8 : 12;
        html.append("<table class='document-grid' cellspacing='0' cellpadding='0' border='0'>");
        if (!includeDelivery) {
            html.append("<colgroup><col width='4%' style='width:4%'><col width='49%' style='width:49%'><col width='12%' style='width:12%'><col width='14%' style='width:14%'><col width='7%' style='width:7%'><col width='14%' style='width:14%'></colgroup>");
        }
        if (includeDelivery) {
            html.append("<tr><td class='bill-label'>BILL TO:</td><td class='bill-name' colspan='3' style='border-left:2px solid #111'>")
                    .append(esc(billTo)).append("</td></tr>");
        } else {
            html.append("<tr><td colspan='6' style='padding:0'><table><tr><td class='bill-label' style='width:12%; white-space:nowrap'>BILL TO:</td><td class='bill-name' style='border-left:2px solid #111'>")
                    .append(esc(billTo)).append("</td></tr></table></td></tr>");
        }
        html.append("<tr><th width='").append(quantityWidth).append("%' style='width:").append(quantityWidth).append("%; border-top:2px solid #111'>QTY</th>");
        if (includeDelivery) {
            html.append("<th width='10%' style='width:10%; border-top:2px solid #111; border-left:2px solid #111'>DLVD</th><th width='10%' style='width:10%; border-top:2px solid #111; border-left:2px solid #111'>DUE</th>");
        }
        html.append(includeDelivery ? "<th style='border-top:2px solid #111; border-left:2px solid #111'>DESCRIPTION</th>" : "<th width='49%' style='width:49%; border-top:2px solid #111; border-left:2px solid #111'>DESCRIPTION</th>");
        if (!includeDelivery) {
            html.append("<th width='").append(unitPriceWidth).append("%' style='width:").append(unitPriceWidth).append("%; font-size:8px; border-top:2px solid #111; border-left:2px solid #111'>U/PRICE</th>")
                    .append("<th width='14%' style='width:14%; font-size:8px; border-top:2px solid #111; border-left:2px solid #111'>ORIG. TOTAL</th>")
                    .append("<th width='7%' style='width:7%; font-size:8px; border-top:2px solid #111; border-left:2px solid #111'>DISC. %</th>")
                    .append("<th width='14%' style='width:14%; border-top:2px solid #111; border-left:2px solid #111'>AMOUNT</th>");
        }
        html.append("</tr>");
        int rows = 0;
        for (DocumentLine line : lines) {
            rows++;
            html.append("<tr class='line-row'><td class='center' style='border-top:2px solid #111'>").append(line.quantity()).append("</td>");
            if (includeDelivery) {
                html.append("<td class='center' style='border-top:2px solid #111; border-left:2px solid #111'>").append(line.deliveredNow() == null ? "" : line.deliveredNow()).append("</td>")
                        .append("<td class='center' style='border-top:2px solid #111; border-left:2px solid #111'>").append(line.remaining() == null ? "" : line.remaining()).append("</td>");
            }
            html.append(includeDelivery ? "<td class='description' style='border-top:2px solid #111; border-left:2px solid #111'>" : "<td class='description' style='border-top:2px solid #111; border-left:2px solid #111'>").append(descriptionHtml(line.description())).append("</td>");
            if (!includeDelivery) {
                html.append("<td class='num' style='font-size:8px; padding:4px 1px; border-top:2px solid #111; border-left:2px solid #111'>").append(esc(priceText(line.unitPrice(), usdExchangeRate))).append("</td>")
                        .append("<td class='num' style='font-size:8px; padding:4px 1px; border-top:2px solid #111; border-left:2px solid #111'>").append(esc(priceText(line.originalTotal(), usdExchangeRate))).append("</td><td class='num' style='font-size:8px; padding:4px 1px; border-top:2px solid #111; border-left:2px solid #111'>").append(esc(percentText(line.discountPercent()))).append("</td>")
                        .append("<td class='num' style='font-size:8px; padding:4px 1px; border-top:2px solid #111; border-left:2px solid #111'>").append(esc(documentMoney(line.discountedAmount(), usdExchangeRate))).append("</td>");
            }
            html.append("</tr>");
        }
        for (int i = 0; i < Math.max(rowsPerPage - rows, 0); i++) {
            html.append("<tr class='blank'>");
            for (int c = 0; c < columns; c++) {
                html.append("<td style='border-top:2px solid #111");
                if (c > 0) html.append("; border-left:2px solid #111");
                html.append("'>&nbsp;</td>");
            }
            html.append("</tr>");
        }
        if (lastPage) {
            if (!settings.footerNote().isBlank()) {
                appendGridNoteRow(html, columns, settings.footerNote());
            }
            if (!includeDelivery) {
                html.append("<tr class='signature-row'><td colspan='2' style='border-top:2px solid #111'></td>");
                appendTotalRowCells(html, "TOTAL SAVED", documentMoney(totalSaved(originalTotal, total), usdExchangeRate));
                html.append("</tr>");
            }
            appendGridSignatureRows(html, columns, totalLabel, total, settings.showSignatures(), showDeliveredBy, receiverLabel,
                    receiverName, payableTotal, usdSubtotal, usdExchangeRate);
            appendGridNoteRow(html, columns, balanceNote);
            appendGridNoteRow(html, columns, validityNote);


        } else {
            appendGridNoteRow(html, columns, "Continued on page " + nextPage);
        }
        html.append("</table>");
    }

    private static void appendGridNoteRow(StringBuilder html, int columns, String note) {
        if (!clean(note).isBlank()) {
            html.append("<tr><td class='grid-note' style='border-top:2px solid #111' colspan='").append(columns).append("'>")
                    .append(esc(note))
                    .append("</td></tr>");
        }
    }

    private static void appendGridSignatureRows(StringBuilder html, int columns, String totalLabel, BigDecimal total,
                                                boolean showSignatures, boolean showDeliveredBy,
                                                boolean receiverLabel, String receiverName, BigDecimal payableTotal, BigDecimal usdSubtotal,
                                                BigDecimal usdExchangeRate) {
        if (showDeliveredBy) {
            html.append("<tr class='signature-row'><td class='signature-label' width='10%' style='width:10%; border-top:2px solid #111'>Team Member Signature:</td>")
                    .append("<td style='border-top:2px solid #111; border-left:2px solid #111' colspan='").append(columns - 1).append("'></td></tr>")
                    .append("<tr class='signature-row'><td class='signature-label' width='10%' style='width:10%; border-top:2px solid #111'>RCVD BY:</td>")
                    .append("<td style='border-top:2px solid #111; border-left:2px solid #111' colspan='").append(columns - 1).append("'>")
                    .append(esc(clean(receiverName))).append("</td></tr>");
            return;
        }
        html.append("<tr class='signature-row'>");
        appendSignatureCell(html, showSignatures, "RECEIVED BY:", "");
        appendTotalRowCells(html, "SUBTOTAL", usdSubtotal == null ? money(total) : SalesDocumentCurrency.formatUsd(usdSubtotal));
        html.append("</tr>");
        if (usdSubtotal != null) {
            BigDecimal adjustment = SalesDocumentCurrency.toUsd(payableTotal, usdExchangeRate).subtract(usdSubtotal);
            if (adjustment.signum() != 0) {
                html.append("<tr class='signature-row'><td colspan='2'></td>");
                appendTotalRowCells(html, "ROUNDING", SalesDocumentCurrency.formatUsd(adjustment));
                html.append("</tr>");
            }
        }
        html.append("<tr class='signature-row'>");
        appendSignatureCell(html, showSignatures, receiverLabel ? "RCVD BY:" : "Team Member Signature:", clean(receiverName));
        appendTotalRowCells(html, "GRAND TOTAL", usdExchangeRate == null
                ? CurrencyFormatter.create(Locale.US).format(CurrencyFormatter.normalize(total))
                : documentMoney(payableTotal, usdExchangeRate));
        html.append("</tr>");
    }

    static BigDecimal totalSaved(BigDecimal originalTotal, BigDecimal subtotal) {
        return originalTotal.subtract(CurrencyFormatter.normalize(subtotal));
    }

    private static void appendTotalRowCells(StringBuilder html, String label, String amount) {
        html.append("<td class='total-label' colspan='2' style=' padding:6px 8px; border-top:2px solid #111; border-left:2px solid #111; font-size:10px; vertical-align:middle'>")
                .append(esc(label)).append("</td><td class='total-amount' colspan='2' style=' padding:6px 8px; border-top:2px solid #111; border-left:2px solid #111; font-size:12px; vertical-align:middle'>")
                .append(esc(amount)).append("</td>");
    }
    private static void appendSignatureCell(StringBuilder html, boolean showSignatures, String label, String name) {
        if (showSignatures) {
            html.append("<td colspan='2' style=' height:36px; padding:6px 8px; border-top:2px solid #111; font-size:10px; font-weight:bold; vertical-align:middle'>")
                    .append(esc(label)).append("&nbsp;&nbsp;").append(esc(name)).append("</td>");
        } else {
            html.append("<td colspan='2' style='border-top:2px solid #111'></td>");
        }
    }
    private static String invoiceBalanceNote(BigDecimal paid, BigDecimal balance, String status,
                                             String paymentMethod, String paymentReference) {
        return invoiceBalanceNote(paid, balance, status, paymentMethod, paymentReference, null);
    }

    private static String invoiceBalanceNote(BigDecimal paid, BigDecimal balance, String status,
                                             String paymentMethod, String paymentReference, BigDecimal usdExchangeRate) {
        StringBuilder note = new StringBuilder("Paid: ").append(documentMoney(paid, usdExchangeRate));
        if ((balance == null ? BigDecimal.ZERO : balance).signum() > 0) {
            note.append("    Balance Due: ").append(documentMoney(balance, usdExchangeRate));
        }
        if (!clean(status).isBlank()) {
            note.append("    Status: ").append(clean(status));
        }
        if (!clean(paymentMethod).isBlank()) {
            note.append("    Payment Method: ").append(clean(paymentMethod));
        }
        if (!clean(paymentReference).isBlank()) {
            note.append("    Reference: ").append(clean(paymentReference));
        }
        return note.toString();
    }

    private static int documentLocationId(ResultSet header) throws SQLException {
        Integer locationId = header.getObject("location_id", Integer.class);
        if (locationId == null || locationId <= 0) {
            throw new SQLException("The document is not assigned to a valid store location.");
        }
        return locationId;
    }

    private static void appendBottomNote(StringBuilder html, String note) {
        beginBottom(html);
        html.append("<div class='note joined-note'>").append(esc(note)).append("</div>");
    }

    private static void appendContinuedFooter(StringBuilder html, int nextPage, BigDecimal originalTotal, BigDecimal payableTotal,
                                           BigDecimal usdExchangeRate) {
        beginBottom(html);
        html.append("<div class='note joined-note'>Continued on page ").append(nextPage).append("</div>");
    }

    private static void appendInvoiceBalance(StringBuilder html, BigDecimal paid, BigDecimal balance, String status) {
        beginBottom(html);
        html.append("<div class='note joined-note'>Paid: ").append(esc(money(paid)))
                .append("&nbsp;&nbsp;&nbsp; Balance Due: ").append(esc(money(balance)))
                .append("&nbsp;&nbsp;&nbsp; Status: ").append(esc(status)).append("</div>");
    }

    private static void appendTotalsAndSignatures(StringBuilder html, String totalLabel, BigDecimal total,
                                                  ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings settings,
                                                  boolean showDeliveredBy, boolean receiverLabel, String receiverName) {
        beginBottom(html);
        if (!settings.footerNote().isBlank()) {
            html.append("<div class='note joined-note'>").append(esc(settings.footerNote())).append("</div>");
        }
        html.append("<table class='joined'><tr class='signature-row'>");
        if (settings.showSignatures()) {
            html.append("<td class='signature-label'>")
                    .append(showDeliveredBy ? "Team Member Signature:" : "RECEIVED BY:")
                    .append("</td><td></td>");
        } else {
            html.append("<td></td>");
        }
        html.append("<td class='total-label' rowspan='2'>").append(esc(clean(totalLabel).toUpperCase(Locale.ROOT))).append("</td>")
                .append("<td class='total-amount' rowspan='2'>").append(esc(money(total))).append("</td></tr><tr class='signature-row'>");
        if (settings.showSignatures()) {
            html.append("<td class='signature-label'>").append(receiverLabel ? "RECEIVED BY:" : "Team Member Signature:").append("</td><td>")
                    .append(esc(clean(receiverName))).append("</td>");
        } else {
            html.append("<td></td>");
        }
        html.append("</tr></table>");
    }

    private static void beginBottom(StringBuilder html) {
        if (html.indexOf("<!--BOTTOM-->") < 0) {
            html.append("</div><!--BOTTOM--><div class='document-bottom'>");
        }
    }

    private static String imageSrc(String path) {
        if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("file:")
                || services.ImageAssetReference.isAssetReference(path)) {
            return path;
        }
        return new java.io.File(path).toURI().toString();
    }

    private static String esc(String value) {
        return clean(value)
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String descriptionHtml(String value){String[]parts=clean(value).split("\\R",2);return esc(parts[0])+(parts.length<2?"":"<br><span class='muted'>"+esc(parts[1])+"</span>");}

    private static String escAttr(String value) {
        return esc(value).replace("'", "&#39;");
    }

    private static String documentMoney(BigDecimal value, BigDecimal usdExchangeRate) {
        return usdExchangeRate == null ? money(value) : SalesDocumentCurrency.format(value, usdExchangeRate);
    }

    private static String priceText(BigDecimal value, BigDecimal usdExchangeRate) {
        return usdExchangeRate == null ? priceText(value) : documentMoney(value, usdExchangeRate);
    }

    private static String priceText(BigDecimal value) {
        NumberFormat format = quotationMoneyFormat();
        format.setMinimumFractionDigits(0);
        return format.format(value == null ? BigDecimal.ZERO : value);
    }

    private static String percentText(BigDecimal value) {
        BigDecimal percent = value == null ? BigDecimal.ZERO : value;
        return percent.setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "%";
    }

    public record DocumentLine(int quantity, Integer deliveredNow, Integer remaining,
                                String description, BigDecimal unitPrice, BigDecimal discountPercent,
                                BigDecimal discountedAmount) {
        BigDecimal originalTotal() {
            return (unitPrice == null ? BigDecimal.ZERO : unitPrice).multiply(BigDecimal.valueOf(quantity));
        }
    }

    /** Pure rendering entry point; callers calculate draft amounts on the store server. */
    public static String renderDraftQuotation(ServerCompanyCustomizationRepository.ReceiptSettings receipt,
            String addressLine4, ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings settings,
            String customer, String phone, String email, String validUntil, String productionDue,
            List<DocumentLine> lines, BigDecimal total, boolean compact) {
        return renderDraftQuotation(receipt, addressLine4, settings, customer, phone, email, validUntil,
                productionDue, lines, total, compact, null);
    }

    public static String renderDraftQuotation(ServerCompanyCustomizationRepository.ReceiptSettings receipt,
            String addressLine4, ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings settings,
            String customer, String phone, String email, String validUntil, String productionDue,
            List<DocumentLine> lines, BigDecimal total, boolean compact, BigDecimal usdExchangeRate) {
        return renderPagedDocument(receipt, addressLine4, settings, settings.quotationTitle(), "UNSAVED",
                java.time.LocalDate.now().format(DATE),
                new String[][]{{"Quotation #", "UNSAVED"}, {"Status", "DRAFT PREVIEW"},
                        {"Valid Until", validUntil}, {"Production Due", productionDue}},
                customer, phone, email, customer, lines, false,
                "Draft preview — save before issuing or printing. " + settings.quotationValidityNote(),
                null, "GRAND TOTAL", total, false, false, null, compact, usdExchangeRate);
    }

    private static void appendQuotationLines(StringBuilder out, Connection conn, long quotationId) throws SQLException {
        appendWrapped(out, "Lines");
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT item_name, sku, quantity, unit_price, discount_percent, discount_amount,
                       vat_rate_percent, vat_amount, line_total, delivery_method, line_notes
                FROM quotation_lines
                WHERE quotation_id = ?
                ORDER BY sort_order, quotation_line_id
                """)) {
            ps.setLong(1, quotationId);
            appendLineRows(out, ps, "quantity");
        }
    }

    private static void appendInvoiceLines(StringBuilder out, Connection conn, long invoiceId) throws SQLException {
        appendWrapped(out, "Lines");
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT item_name, sku, quantity_invoiced AS quantity, quantity_delivered,
                       unit_price, discount_percent, discount_amount, vat_rate_percent, vat_amount,
                       line_total, delivery_method, line_notes
                FROM invoice_lines
                WHERE invoice_id = ?
                ORDER BY sort_order, invoice_line_id
                """)) {
            ps.setLong(1, invoiceId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    appendWrapped(out, rs.getString("item_name") + "  SKU: " + clean(rs.getString("sku")));
                    appendWrapped(out, "  Qty: " + rs.getInt("quantity")
                            + "  Method: " + clean(rs.getString("delivery_method"))
                            + "  Unit: " + money(rs.getBigDecimal("unit_price"))
                            + "  Discount: " + money(rs.getBigDecimal("discount_amount"))
                            + "  VAT: " + money(rs.getBigDecimal("vat_amount"))
                            + "  Total: " + money(rs.getBigDecimal("line_total")));
                    if (!clean(rs.getString("line_notes")).isBlank()) {
                        appendWrapped(out, "  Notes: " + rs.getString("line_notes"));
                    }
                }
            }
        }
    }

    private static void appendDeliveryLines(StringBuilder out, Connection conn, long deliveryEventId) throws SQLException {
        appendWrapped(out, "Delivered Items");
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT item_name, quantity_delivered, quantity_remaining
                FROM invoice_delivery_lines
                WHERE invoice_delivery_event_id = ?
                ORDER BY invoice_delivery_line_id
                """)) {
            ps.setLong(1, deliveryEventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    appendWrapped(out, rs.getString("item_name")
                            + "  Delivered: " + rs.getInt("quantity_delivered")
                            + "  Remaining: " + rs.getInt("quantity_remaining"));
                }
            }
        }
    }

    private static void appendRemainingInvoiceLines(StringBuilder out, Connection conn, long invoiceId) throws SQLException {
        appendWrapped(out, "Remaining Items");
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT item_name, quantity_invoiced - quantity_delivered AS remaining
                FROM invoice_lines
                WHERE invoice_id = ?
                  AND quantity_invoiced > quantity_delivered
                ORDER BY sort_order, invoice_line_id
                """)) {
            ps.setLong(1, invoiceId);
            try (ResultSet rs = ps.executeQuery()) {
                boolean any = false;
                while (rs.next()) {
                    any = true;
                    appendWrapped(out, rs.getString("item_name") + "  Remaining: " + rs.getInt("remaining"));
                }
                if (!any) {
                    appendWrapped(out, "All invoice lines have been delivered.");
                }
            }
        }
    }

    private static void appendLineRows(StringBuilder out, PreparedStatement ps, String quantityColumn) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                appendWrapped(out, rs.getString("item_name") + "  SKU: " + clean(rs.getString("sku")));
                appendWrapped(out, "  Qty: " + rs.getInt(quantityColumn)
                        + "  Method: " + clean(rs.getString("delivery_method"))
                        + "  Unit: " + money(rs.getBigDecimal("unit_price"))
                        + "  Discount: " + money(rs.getBigDecimal("discount_amount"))
                        + "  VAT: " + money(rs.getBigDecimal("vat_amount"))
                        + "  Total: " + money(rs.getBigDecimal("line_total")));
                if (!clean(rs.getString("line_notes")).isBlank()) {
                    appendWrapped(out, "  Notes: " + rs.getString("line_notes"));
                }
            }
        }
    }

    private static void appendLetterhead(StringBuilder out, ServerCompanyCustomizationRepository.ReceiptSettings settings, String title) {
        appendCentered(out, settings.companyName());
        if (!settings.headerLine().isBlank()) {
            appendCentered(out, settings.headerLine());
        }
        appendCentered(out, title);
        appendRule(out);
    }

    private static void appendFooterAndSignatures(StringBuilder out, ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings settings) {
        if (!settings.footerNote().isBlank()) {
            appendRule(out);
            appendWrapped(out, settings.footerNote());
        }
        if (settings.showSignatures()) {
            appendSignatures(out);
        }
    }

    private static void appendSignatures(StringBuilder out) {
        appendRule(out);
        out.append("RECEIVED BY: ").append("_".repeat(54)).append('\n').append('\n');
        out.append("Team Member Signature: ").append("_".repeat(54)).append('\n');
    }

    private static void appendField(StringBuilder out, String label, String value) {
        appendWrapped(out, label + ": " + clean(value));
    }

    private static void appendMoney(StringBuilder out, String label, BigDecimal value) {
        appendWrapped(out, label + ": " + money(value));
    }

    private static void appendRule(StringBuilder out) {
        out.append("-".repeat(WIDTH)).append('\n');
    }

    private static void appendCentered(StringBuilder out, String value) {
        for (String line : (value == null ? "" : value).replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String text = trim(clean(line), WIDTH);
            int left = Math.max((WIDTH - text.length()) / 2, 0);
            out.append(" ".repeat(left)).append(text).append('\n');
        }
    }

    private static void appendWrapped(StringBuilder out, String value) {
        String text = clean(value);
        if (text.isBlank()) {
            return;
        }
        StringBuilder line = new StringBuilder();
        for (String word : text.split("\\s+")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (candidate.length() <= WIDTH) {
                line = new StringBuilder(candidate);
            } else {
                out.append(trim(line.toString(), WIDTH)).append('\n');
                line = new StringBuilder(word);
            }
        }
        if (!line.isEmpty()) {
            out.append(trim(line.toString(), WIDTH)).append('\n');
        }
    }

    private static String date(ResultSet rs, String column) throws SQLException {
        java.sql.Date date = rs.getDate(column);
        return date == null ? "" : DATE.format(date.toLocalDate());
    }

    private static String vatLabel(ResultSet rs) throws SQLException {
        String mode = clean(rs.getString("vat_mode"));
        BigDecimal rate = rs.getBigDecimal("vat_rate_percent");
        if (mode.isBlank()) {
            return "Off";
        }
        return mode + " / " + (rate == null ? BigDecimal.ZERO : rate).stripTrailingZeros().toPlainString() + "%";
    }

    private static BigDecimal money(String value) {
        return new BigDecimal(value);
    }

    private static String money(BigDecimal value) {
        return MONEY.format(value == null ? BigDecimal.ZERO : value);
    }

    private static String trim(String value, int width) {
        return value.length() <= width ? value : value.substring(0, width);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
