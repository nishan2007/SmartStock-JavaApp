package services;

import data.DB;
import managers.SessionManager;
import services.QuotationInvoiceViewService.QuotationWorkspace;
import services.QuotationInvoiceViewService.WorkspaceDelivery;
import services.QuotationInvoiceViewService.WorkspaceInvoice;
import services.QuotationInvoiceViewService.WorkspacePayment;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public final class ServerQuotationInvoiceViewService {
    private static final String RELATED_INVOICES = """
            WITH related_invoices AS (
                SELECT invoice_id, invoice_number, status, invoice_date, total_amount, amount_paid, balance_due, usd_exchange_rate
                FROM invoices WHERE quotation_id = ?
            )
            """;

    private static final String QUOTE_SUMMARY = """
            SELECT q.quotation_id, q.quotation_number, q.customer_name, q.status, q.valid_until,
                   q.total_amount, q.usd_exchange_rate, progress.payment_status, progress.delivery_status
            FROM quotations q
            CROSS JOIN LATERAL (
                SELECT CASE WHEN COUNT(*) = 0 THEN NULL
                            WHEN BOOL_AND(i.payment_status = 'PAID' AND i.balance_due <= 0) THEN 'PAID'
                            WHEN BOOL_OR(i.amount_paid > 0) THEN 'PARTIAL'
                            ELSE 'UNPAID' END AS payment_status,
                       CASE WHEN COUNT(*) = 0 THEN NULL
                            WHEN BOOL_AND(i.status = 'DELIVERED') THEN 'DELIVERED'
                            WHEN BOOL_OR(i.status IN ('PARTIALLY_DELIVERED', 'DELIVERED')) THEN 'PARTIALLY_DELIVERED'
                            ELSE 'OPEN' END AS delivery_status
                FROM invoices i
                WHERE i.quotation_id = q.quotation_id AND i.status <> 'CANCELLED'
            ) progress
            """;

    private static QuotationInvoiceViewService.QuotationSummary quoteSummary(ResultSet row) throws SQLException {
        return new QuotationInvoiceViewService.QuotationSummary(row.getLong("quotation_id"),
                row.getString("quotation_number"), row.getString("customer_name"), quotationStatus(row),
                row.getDate("valid_until"), row.getBigDecimal("total_amount"), row.getBigDecimal("usd_exchange_rate"),
                row.getString("payment_status"), row.getString("delivery_status"));
    }

    private ServerQuotationInvoiceViewService() {
    }

    public static QuotationWorkspace loadQuotationWorkspace(Connection connection, long quotationId) throws SQLException {
        var quotations = workspaceRows(connection, quotationId, QUOTE_SUMMARY + " WHERE q.quotation_id = ?",
                ServerQuotationInvoiceViewService::quoteSummary);
        if (quotations.isEmpty()) return null;

        var invoices = workspaceRows(connection, quotationId, RELATED_INVOICES + """
                SELECT i.invoice_id, i.invoice_number, i.status, i.invoice_date, i.total_amount,
                       i.amount_paid, i.balance_due, quantities.ordered, quantities.delivered, i.usd_exchange_rate
                FROM related_invoices i
                CROSS JOIN LATERAL (
                    SELECT COALESCE(SUM(l.quantity_invoiced), 0) AS ordered,
                           COALESCE(SUM(l.quantity_delivered), 0) AS delivered
                    FROM invoice_lines l WHERE l.invoice_id = i.invoice_id
                ) quantities
                ORDER BY i.invoice_date DESC, i.invoice_id DESC
                """, row -> new WorkspaceInvoice(row.getLong(1), row.getString(2), row.getString(3),
                row.getString(4), row.getBigDecimal(5), row.getBigDecimal(6), row.getBigDecimal(7),
                row.getLong(8), row.getLong(9), row.getBigDecimal(10)));
        var deliveries = workspaceRows(connection, quotationId, RELATED_INVOICES + """
                SELECT d.invoice_delivery_event_id, i.invoice_id, d.delivery_number,
                       CASE WHEN EXISTS (
                           SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id = i.invoice_id
                           AND a.action_type = 'DELIVERY_CANCELLED' AND a.field_name = 'cancelled_document_id'
                           AND a.old_value = d.invoice_delivery_event_id::text
                       ) THEN 'CANCELLED' ELSE 'POSTED' END,
                       d.created_at, d.delivery_method, quantities.units
                FROM related_invoices i
                JOIN invoice_delivery_events d ON d.invoice_id = i.invoice_id
                CROSS JOIN LATERAL (
                    SELECT COALESCE(SUM(l.quantity_delivered), 0) AS units
                    FROM invoice_delivery_lines l WHERE l.invoice_delivery_event_id = d.invoice_delivery_event_id
                ) quantities
                ORDER BY d.created_at DESC, d.invoice_delivery_event_id DESC
                """, row -> new WorkspaceDelivery(row.getLong(1), row.getLong(2), row.getString(3),
                row.getString(4), row.getString(5), row.getString(6), row.getLong(7)));
        var payments = workspaceRows(connection, quotationId, RELATED_INVOICES + """
                , allocations AS (
                    SELECT a.invoice_id, a.payment_transaction_id AS transaction_id, SUM(a.amount) AS amount
                    FROM related_invoices i JOIN customer_account_payment_allocations a ON a.invoice_id = i.invoice_id
                    GROUP BY a.invoice_id, a.payment_transaction_id
                ), payment_targets AS (
                    SELECT invoice_id, transaction_id FROM allocations
                    UNION
                    SELECT t.invoice_id, t.transaction_id
                    FROM related_invoices i JOIN customer_account_transactions t ON t.invoice_id = i.invoice_id
                    WHERE t.transaction_type = 'PAYMENT'
                )
                SELECT t.transaction_id, p.invoice_id, t.customer_id,
                       COALESCE(t.payment_id, 'PAY-' || LPAD(t.transaction_id::text, 6, '0')),
                       CASE WHEN EXISTS (
                           SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id = p.invoice_id
                           AND a.action_type = 'PAYMENT_CANCELLED' AND a.field_name = 'cancelled_document_id'
                           AND a.old_value = t.transaction_id::text
                       ) THEN 'CANCELLED' ELSE 'POSTED' END,
                       t.created_at, t.payment_method, COALESCE(a.amount, ABS(t.amount)), t.invoice_id = p.invoice_id
                FROM payment_targets p JOIN customer_account_transactions t ON t.transaction_id = p.transaction_id
                LEFT JOIN allocations a ON a.invoice_id = p.invoice_id AND a.transaction_id = p.transaction_id
                WHERE t.transaction_type = 'PAYMENT'
                ORDER BY t.created_at DESC, t.transaction_id DESC, p.invoice_id DESC
                """, row -> new WorkspacePayment(row.getLong(1), row.getLong(2), row.getInt(3), row.getString(4),
                row.getString(5), row.getString(6), row.getString(7), row.getBigDecimal(8), row.getBoolean(9)));
        var audit = workspaceRows(connection, quotationId, """
                WITH selected_quote AS (SELECT quotation_id, quotation_number FROM quotations WHERE quotation_id = ?)
                SELECT a.created_at, 'Quotation #' || q.quotation_number AS document,
                       a.action_type, a.field_name, a.old_value, a.new_value, a.user_name, a.reason,
                       a.quotation_audit_id AS audit_id
                FROM selected_quote q JOIN quotation_audit_log a ON a.quotation_id = q.quotation_id
                UNION ALL
                SELECT a.created_at, 'Invoice #' || i.invoice_number,
                       a.action_type, a.field_name, a.old_value, a.new_value, a.user_name, a.reason, a.invoice_audit_id
                FROM selected_quote q JOIN invoices i ON i.quotation_id = q.quotation_id
                JOIN invoice_audit_log a ON a.invoice_id = i.invoice_id
                ORDER BY created_at DESC, document, audit_id DESC
                """, row -> new QuotationInvoiceViewService.AuditEntry(row.getString(1), row.getString(2),
                row.getString(3), row.getString(4), row.getString(5), row.getString(6), row.getString(7), row.getString(8)));
        return new QuotationWorkspace(quotations.get(0), invoices, deliveries, payments, audit);
    }

    @FunctionalInterface
    private interface WorkspaceRow<T> {
        T read(ResultSet row) throws SQLException;
    }

    private static <T> List<T> workspaceRows(Connection connection, long id, String sql, WorkspaceRow<T> mapper)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                List<T> result = new ArrayList<>();
                while (rows.next()) result.add(mapper.read(rows));
                return result;
            }
        }
    }

    private static String quotationStatus(ResultSet row) throws SQLException {
        return QuotationExpiry.effectiveStatus(row.getString("status"), row.getObject("valid_until", java.time.LocalDate.class));
    }

    public static List<QuotationInvoiceViewService.QuotationSummary> listQuotations() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement(QUOTE_SUMMARY
                    + " ORDER BY q.created_at DESC, q.quotation_id DESC LIMIT 300");
                 ResultSet rs = ps.executeQuery()) {
                List<QuotationInvoiceViewService.QuotationSummary> rows = new ArrayList<>();
                while (rs.next()) rows.add(quoteSummary(rs));
                return rows;
            }
        }
    }

    public static List<InvoiceSummary> listInvoices() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT invoice_id, invoice_number, customer_name, status, payment_status, balance_due, quotation_number, usd_exchange_rate
                    FROM invoices
                    ORDER BY created_at DESC, invoice_id DESC
                    LIMIT 300
                    """);
                 ResultSet rs = ps.executeQuery()) {
                List<InvoiceSummary> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new InvoiceSummary(
                            rs.getLong("invoice_id"),
                            rs.getString("invoice_number"),
                            rs.getString("customer_name"),
                            rs.getString("status"),
                            rs.getString("payment_status"),
                            rs.getBigDecimal("balance_due"),
                            rs.getString("quotation_number"), rs.getBigDecimal("usd_exchange_rate")
                    ));
                }
                return rows;
            }
        }
    }

    public static List<DeliverySummary> listDeliveries() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT de.invoice_delivery_event_id, de.delivery_number, so.invoice_number,
                           so.customer_name, de.delivery_method, so.balance_due, de.created_at,
                           CASE WHEN EXISTS(SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id=de.invoice_id AND a.action_type='DELIVERY_CANCELLED' AND a.field_name='cancelled_document_id' AND a.old_value=de.invoice_delivery_event_id::text) THEN 'CANCELLED' ELSE 'POSTED' END AS cancellation_status
                    FROM invoice_delivery_events de
                    JOIN invoices so ON so.invoice_id = de.invoice_id
                    ORDER BY de.created_at DESC, de.invoice_delivery_event_id DESC
                    LIMIT 300
                    """);
                 ResultSet rs = ps.executeQuery()) {
                List<DeliverySummary> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new DeliverySummary(
                            rs.getLong("invoice_delivery_event_id"),
                            rs.getString("delivery_number"),
                            rs.getString("invoice_number"),
                            rs.getString("customer_name"),
                            rs.getString("delivery_method"),
                            rs.getBigDecimal("balance_due"),
                            rs.getString("created_at"), rs.getString("cancellation_status")
                    ));
                }
                return rows;
            }
        }
    }

    public static List<PaymentSummary> listPayments() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT t.transaction_id, t.customer_id, i.invoice_number,
                           COALESCE(i.customer_name, ca.name, '') AS customer_name,
                           ABS(t.amount) AS payment_amount,
                           COALESCE(t.payment_method, '') AS payment_method,
                           COALESCE(t.payment_reference, '') AS payment_reference,
                           COALESCE(t.user_name, '') AS taken_by, t.created_at,
                           CASE WHEN EXISTS(SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id=t.invoice_id AND a.action_type='PAYMENT_CANCELLED' AND a.field_name='cancelled_document_id' AND a.old_value=t.transaction_id::text) THEN 'CANCELLED' ELSE 'POSTED' END AS cancellation_status
                    FROM customer_account_transactions t
                    JOIN invoices i ON i.invoice_id = t.invoice_id
                    LEFT JOIN customer_accounts ca ON ca.customer_id = t.customer_id
                    WHERE t.transaction_type = 'PAYMENT'
                    ORDER BY t.created_at DESC, t.transaction_id DESC
                    LIMIT 500
                    """); ResultSet rs = ps.executeQuery()) {
                List<PaymentSummary> rows = new ArrayList<>();
                while (rs.next()) rows.add(new PaymentSummary(
                        rs.getLong("transaction_id"), rs.getInt("customer_id"),
                        rs.getString("invoice_number"), rs.getString("customer_name"),
                        rs.getBigDecimal("payment_amount"), rs.getString("payment_method"),
                        rs.getString("payment_reference"), rs.getString("taken_by"),
                        rs.getString("created_at"), rs.getString("cancellation_status")));
                return rows;
            }
        }
    }

    public static List<AuditEntry> listAudit() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT a.created_at AS audit_created_at, 'Quotation #' || q.quotation_number AS document,
                           a.action_type, a.field_name, a.old_value, a.new_value, a.user_name, a.reason
                    FROM quotation_audit_log a
                    JOIN quotations q ON q.quotation_id = a.quotation_id
                    UNION ALL
                    SELECT a.created_at AS audit_created_at, 'Invoice #' || o.invoice_number AS document,
                           a.action_type, a.field_name, a.old_value, a.new_value, a.user_name, a.reason
                    FROM invoice_audit_log a
                    JOIN invoices o ON o.invoice_id = a.invoice_id
                    ORDER BY audit_created_at DESC
                    LIMIT 400
                    """);
                 ResultSet rs = ps.executeQuery()) {
                List<AuditEntry> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new AuditEntry(
                            rs.getString("audit_created_at"),
                            rs.getString("document"),
                            rs.getString("action_type"),
                            rs.getString("field_name"),
                            rs.getString("old_value"),
                            rs.getString("new_value"),
                            rs.getString("user_name"),
                            rs.getString("reason")
                    ));
                }
                return rows;
            }
        }
    }

    public static List<PaymentSummary> listInvoicePayments(long invoiceId) throws SQLException {
        try (Connection conn = DB.getConnection(); PreparedStatement ps = conn.prepareStatement("""
                SELECT t.transaction_id, t.customer_id, i.invoice_number,
                       COALESCE(i.customer_name, ca.name, '') AS customer_name,
                       ABS(t.amount) AS payment_amount, COALESCE(t.payment_method, '') AS payment_method,
                       COALESCE(t.payment_reference, '') AS payment_reference,
                       COALESCE(t.user_name, '') AS taken_by, t.created_at,
                           CASE WHEN EXISTS(SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id=t.invoice_id AND a.action_type='PAYMENT_CANCELLED' AND a.field_name='cancelled_document_id' AND a.old_value=t.transaction_id::text) THEN 'CANCELLED' ELSE 'POSTED' END AS cancellation_status
                FROM customer_account_transactions t
                JOIN invoices i ON i.invoice_id = t.invoice_id
                LEFT JOIN customer_accounts ca ON ca.customer_id = t.customer_id
                WHERE t.transaction_type = 'PAYMENT' AND t.invoice_id = ?
                ORDER BY t.created_at DESC, t.transaction_id DESC
                LIMIT 500
                """)) {
            ps.setLong(1, invoiceId);
            try (ResultSet rs = ps.executeQuery()) {
                List<PaymentSummary> rows = new ArrayList<>();
                while (rs.next()) rows.add(new PaymentSummary(rs.getLong("transaction_id"), rs.getInt("customer_id"),
                        rs.getString("invoice_number"), rs.getString("customer_name"), rs.getBigDecimal("payment_amount"),
                        rs.getString("payment_method"), rs.getString("payment_reference"), rs.getString("taken_by"), rs.getString("created_at"), rs.getString("cancellation_status")));
                return rows;
            }
        }
    }

    public static List<CustomerOption> listCustomers() throws SQLException {
        try (Connection conn = DB.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT customer_id, account_number, name, COALESCE((SELECT LOWER(BTRIM(ct.name)) IN ('business','businesses') FROM customer_types ct WHERE ct.customer_type_id=customer_accounts.customer_type_id),FALSE) AS business_account,COALESCE(invoice_discount_enabled,FALSE),COALESCE(invoice_discount_percent,0),COALESCE(phone,'')
                     FROM customer_accounts
                     WHERE is_active = TRUE
                     ORDER BY business_account DESC, name
                     LIMIT 500
                     """);
             ResultSet rs = ps.executeQuery()) {
            List<CustomerOption> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new CustomerOption(
                        rs.getInt("customer_id"),
                        rs.getString("account_number"),
                        rs.getString("name"),
                        rs.getBoolean("business_account"),rs.getBoolean(5),rs.getBigDecimal(6),rs.getString(7)
                ));
            }
            return rows;
        }
    }

    public static List<CustomerOption> searchCustomers(String searchText) throws SQLException {
        String search = searchText == null ? "" : searchText.trim();
        String pattern = "%" + search + "%";
        try (Connection conn = DB.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT customer_id, account_number, name, COALESCE((SELECT LOWER(BTRIM(ct.name)) IN ('business','businesses') FROM customer_types ct WHERE ct.customer_type_id=customer_accounts.customer_type_id),FALSE) AS business_account,COALESCE(invoice_discount_enabled,FALSE),COALESCE(invoice_discount_percent,0),COALESCE(phone,'')
                     FROM customer_accounts
                     WHERE is_active = TRUE
                       AND (
                            ? = ''
                            OR name ILIKE ?
                            OR COALESCE(account_number, '') ILIKE ?
                            OR COALESCE(phone, '') ILIKE ?
                            OR COALESCE(email, '') ILIKE ?
                       )
                     ORDER BY business_account DESC, name
                     LIMIT 75
                     """)) {
            ps.setString(1, search);
            ps.setString(2, pattern);
            ps.setString(3, pattern);
            ps.setString(4, pattern);
            ps.setString(5, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                List<CustomerOption> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new CustomerOption(
                            rs.getInt("customer_id"),
                            rs.getString("account_number"),
                            rs.getString("name"),
                            rs.getBoolean("business_account"),rs.getBoolean(5),rs.getBigDecimal(6),rs.getString(7)
                    ));
                }
                return rows;
            }
        }
    }

    public static QuotationEditData loadQuotationForEdit(long quotationId) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT quotation_id, quotation_number, customer_id, customer_name, status, valid_until, production_due_date, quotation_notes, usd_exchange_rate
                    FROM quotations
                    WHERE quotation_id = ?
                    """)) {
                ps.setLong(1, quotationId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("Sales quotation not found.");
                    }
                    QuotationEditData header = new QuotationEditData(
                            rs.getLong("quotation_id"),
                            rs.getString("quotation_number"),
                            rs.getInt("customer_id"),
                            rs.getString("customer_name"),
                            quotationStatus(rs),
                            rs.getDate("valid_until"),
                            rs.getDate("production_due_date"),
                            rs.getString("quotation_notes"),
                            loadQuotationLines(conn, quotationId), rs.getBigDecimal("usd_exchange_rate")
                    );
                    return header;
                }
            }
        }
    }

    private static List<QuotationEditLine> loadQuotationLines(Connection conn, long quotationId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT product_id, item_name, sku, quantity, unit_price, original_unit_price,
                       discount_percent, delivery_method, line_notes,
                       price_override_reason, price_override_by_user_id, price_override_by_name, custom_configuration
                FROM quotation_lines
                WHERE quotation_id = ?
                ORDER BY sort_order, quotation_line_id
                """)) {
            ps.setLong(1, quotationId);
            try (ResultSet rs = ps.executeQuery()) {
                List<QuotationEditLine> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new QuotationEditLine(
                            rs.getObject("product_id") == null ? null : rs.getInt("product_id"),
                            rs.getString("item_name"),
                            rs.getString("sku"),
                            rs.getInt("quantity"),
                            rs.getBigDecimal("unit_price"),
                            rs.getBigDecimal("original_unit_price"),
                            rs.getBigDecimal("discount_percent"),
                            rs.getString("delivery_method"),
                            rs.getString("line_notes"),
                            rs.getString("price_override_reason"),
                            rs.getObject("price_override_by_user_id") == null ? null : rs.getInt("price_override_by_user_id"),
                            rs.getString("price_override_by_name"),
                            rs.getString("custom_configuration")==null?null:LanJson.create().fromJson(rs.getString("custom_configuration"),ServerQuotationInvoiceService.CustomLineInput.class)
                    ));
                }
                return rows;
            }
        }
    }

    public static List<ProductOption> listProducts() throws SQLException {
        return searchProducts("");
    }

    public static List<ProductOption> searchProducts(String searchText) throws SQLException {
        String search = searchText == null ? "" : searchText.trim();
        Integer locationId = ServerRequestIdentity.locationId();
        String sql = """
                     SELECT p.product_id,
                            p.name,
                            COALESCE(p.sku, '') AS sku,
                            COALESCE(p.barcode, '') AS barcode,
                            COALESCE(p.description, '') AS description,
                            p.price
                     FROM products p
                     WHERE p.is_active = TRUE
                       AND %s
                     ORDER BY name
                     LIMIT 75
                     """.formatted(ProductSearchHelper.predicate("p", locationId, search));
        try (Connection conn = DB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ProductSearchHelper.bindTokens(ps, 1, search);
            try (ResultSet rs = ps.executeQuery()) {
                List<ProductOption> rows = new ArrayList<>();
                rows.add(new ProductOption(null, "Manual line", "", "", "", BigDecimal.ZERO));
                while (rs.next()) {
                    rows.add(new ProductOption(
                            rs.getInt("product_id"),
                            rs.getString("name"),
                            rs.getString("sku"),
                            rs.getString("barcode"),
                            rs.getString("description"),
                            rs.getBigDecimal("price")
                    ));
                }
                return rows;
            }
        }
    }

    public static List<DeliverableLine> listDeliverableLines(long invoiceId) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            return listDeliverableLines(conn, invoiceId);
        }
    }

    static List<DeliverableLine> listDeliverableLines(Connection conn, long invoiceId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT sol.invoice_line_id, sol.product_id, sol.item_name,
                           sol.quantity_invoiced, sol.quantity_delivered,
                           sol.quantity_invoiced - sol.quantity_delivered AS remaining,
                           so.location_id
                    FROM invoice_lines sol
                    JOIN invoices so ON so.invoice_id = sol.invoice_id
                    WHERE sol.invoice_id = ?
                      AND sol.quantity_invoiced > sol.quantity_delivered
                    ORDER BY sol.sort_order, sol.invoice_line_id
                """)) {
            ps.setLong(1, invoiceId);
            try (ResultSet rs = ps.executeQuery()) {
                List<DeliverableLine> rows = new ArrayList<>();
                while (rs.next()) {
                    Integer productId = rs.getObject("product_id") == null ? null : rs.getInt("product_id");
                    Integer locationId = rs.getObject("location_id") == null ? null : rs.getInt("location_id");
                    rows.add(new DeliverableLine(
                            rs.getLong("invoice_line_id"),
                            productId,
                            rs.getString("item_name"),
                            rs.getInt("quantity_invoiced"),
                            rs.getInt("quantity_delivered"),
                            rs.getInt("remaining"),
                            ServerQuotationInvoiceService.availableStock(conn, productId, locationId)
                    ));
                }
                return rows;
            }
        }
    }

    public static InvoiceFinancials loadInvoiceFinancials(long invoiceId) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            QuotationInvoiceSchemaInstaller.ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT i.invoice_id, i.invoice_number, i.total_amount, i.amount_paid, i.balance_due, i.usd_exchange_rate,
                           COALESCE(ca.current_balance, 0) AS customer_balance,
                           COALESCE(ca.credit_limit, 0) AS credit_limit,
                           GREATEST(COALESCE(ca.credit_limit, 0) - GREATEST(COALESCE(ca.current_balance, 0) - (COALESCE((SELECT SUM(pm.amount-pm.amount_paid) FROM phone_minutes_sales pm WHERE pm.customer_id=ca.customer_id AND pm.payment_method='CREDIT' AND pm.reversed_at IS NULL),0)+COALESCE((SELECT SUM(mr.document_balance) FROM sync_cross_store_customer_history_cache mr WHERE mr.customer_id=ca.customer_id AND mr.event_type='MINUTES' AND mr.cache_status='CURRENT'),0)),0), 0) AS available_credit,
                           i.customer_id,
                           COALESCE(ca.name, '') AS customer_name,
                           COALESCE(ca.require_charge_authorization, FALSE) AS require_charge_authorization,
                           EXISTS (SELECT 1 FROM customer_account_transactions t
                                   WHERE t.invoice_id=i.invoice_id AND t.transaction_type='INVOICE_CREDIT') AS account_charged
                    FROM invoices i
                    LEFT JOIN customer_accounts ca ON ca.customer_id = i.customer_id
                    WHERE i.invoice_id = ?
                    """)) {
                ps.setLong(1, invoiceId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("Sales invoice not found.");
                    }
                    BigDecimal total = rs.getBigDecimal("total_amount");
                    BigDecimal paid = rs.getBigDecimal("amount_paid");
                    BigDecimal due = rs.getBigDecimal("balance_due");
                    if (paid != null && paid.signum() == 0 && due != null && due.signum() > 0
                            && !rs.getBoolean("account_charged") && total != null
                            && ServerQuotationInvoiceService.payableTotal(total).signum() > 0) {
                        total = ServerQuotationInvoiceService.payableTotal(total);
                        due = total;
                    }
                    return new InvoiceFinancials(
                            rs.getLong("invoice_id"),
                            rs.getString("invoice_number"),
                            total,
                            paid,
                            due,
                            rs.getBigDecimal("customer_balance"),
                            rs.getBigDecimal("credit_limit"),
                            rs.getBigDecimal("available_credit"), rs.getInt("customer_id"),
                            rs.getString("customer_name"), rs.getBoolean("require_charge_authorization"), rs.getBigDecimal("usd_exchange_rate")
                    );
                }
            }
        }
    }

    public record QuotationEditData(long quotationId, String quotationNumber, int customerId, String customerName,
                                String status, Date validUntil, Date productionDueDate,String notes, List<QuotationEditLine> lines, BigDecimal usdExchangeRate) {
    }

    public record QuotationEditLine(Integer productId, String itemName, String sku, int quantity,
                                BigDecimal unitPrice, BigDecimal originalUnitPrice,
                                BigDecimal discountPercent, String deliveryMethod, String notes,
                                String priceOverrideReason, Integer priceOverrideByUserId,
                                String priceOverrideByName,ServerQuotationInvoiceService.CustomLineInput custom) {
    }

    public record InvoiceSummary(long invoiceId, String invoiceNumber, String customerName, String status,
                               String paymentStatus, BigDecimal balanceDue, String quotationNumber, BigDecimal usdExchangeRate) {
    }

    public record DeliverySummary(long deliveryEventId, String deliveryNumber, String invoiceNumber,
                                  String customerName, String deliveryMethod, BigDecimal balanceDue, String createdAt, String status) {
    }

    public record PaymentSummary(long transactionId, int customerId, String invoiceNumber,
                                 String customerName, BigDecimal amount, String paymentMethod,
                                 String paymentReference, String takenBy, String createdAt, String status) {
    }

    public record InvoiceFinancials(long invoiceId, String invoiceNumber, BigDecimal totalAmount,
                                  BigDecimal amountPaid, BigDecimal balanceDue, BigDecimal customerBalance,
                                  BigDecimal creditLimit, BigDecimal availableCredit,int customerId,String customerName,boolean requireChargeAuthorization, BigDecimal usdExchangeRate) {
    }

    public record AuditEntry(String createdAt, String document, String actionType, String fieldName,
                             String oldValue, String newValue, String userName, String reason) {
    }

    public record CustomerOption(int customerId, String accountNumber, String name, boolean business,boolean invoiceDiscountEnabled,BigDecimal invoiceDiscountPercent,String phone) {
        public CustomerOption(int customerId,String accountNumber,String name,boolean business){this(customerId,accountNumber,name,business,false,BigDecimal.ZERO,null);}
        public CustomerOption(int customerId,String accountNumber,String name,boolean business,boolean enabled,BigDecimal percent){this(customerId,accountNumber,name,business,enabled,percent,null);}
        @Override
        public String toString() {
            return (business ? "[Business] " : "") + name
                    + (accountNumber == null || accountNumber.isBlank() ? "" : " (" + accountNumber + ")");
        }
    }

    public record ProductOption(Integer productId, String name, String sku, String barcode, String description, BigDecimal price) {
        @Override
        public String toString() {
            if (productId == null) {
                return name;
            }
            String code = sku == null || sku.isBlank() ? barcode : sku;
            return name + (code == null || code.isBlank() ? "" : " (" + code + ")");
        }
    }

    public record DeliverableLine(long invoiceLineId, Integer productId, String itemName, int quantityInvoiceed,
                                  int quantityDelivered, int remaining, int availableStock) {
    }
}
