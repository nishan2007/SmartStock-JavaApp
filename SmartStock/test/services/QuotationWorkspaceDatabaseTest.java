package services;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class QuotationWorkspaceDatabaseTest {
    @Test void loadsOnlyTheSelectedQuotationsDocumentsAndAuditIncludingAllocatedPayments() throws Exception {
        String url = System.getProperty("smartstock.test.jdbc", "");
        assumeTrue(!url.isBlank());
        try (var connection = DriverManager.getConnection(url, System.getProperty("smartstock.test.dbUser", ""),
                System.getProperty("smartstock.test.dbPassword", "")); var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TEMP TABLE quotations (quotation_id bigint PRIMARY KEY, quotation_number text,
                        customer_name text, status text, valid_until date, total_amount numeric, usd_exchange_rate numeric);
                    CREATE TEMP TABLE invoices (invoice_id bigint PRIMARY KEY, quotation_id bigint,
                        invoice_number text, status text, invoice_date date, total_amount numeric,
                        amount_paid numeric, balance_due numeric, usd_exchange_rate numeric);
                    CREATE TEMP TABLE invoice_lines (invoice_id bigint, quantity_invoiced int, quantity_delivered int);
                    CREATE TEMP TABLE invoice_delivery_events (invoice_delivery_event_id bigint PRIMARY KEY, invoice_id bigint,
                        delivery_number text, created_at timestamptz, delivery_method text);
                    CREATE TEMP TABLE invoice_delivery_lines (invoice_delivery_event_id bigint, quantity_delivered int);
                    CREATE TEMP TABLE customer_account_transactions (transaction_id bigint PRIMARY KEY, invoice_id bigint,
                        customer_id int, payment_id text, created_at timestamptz, payment_method text,
                        amount numeric, transaction_type text);
                    CREATE TEMP TABLE customer_account_payment_allocations (payment_transaction_id bigint,
                        invoice_id bigint, amount numeric);
                    CREATE TEMP TABLE quotation_audit_log (quotation_audit_id bigint PRIMARY KEY, quotation_id bigint,
                        action_type text, field_name text, old_value text, new_value text, user_name text,
                        reason text, created_at timestamptz);
                    CREATE TEMP TABLE invoice_audit_log (invoice_audit_id bigint PRIMARY KEY, invoice_id bigint,
                        action_type text, field_name text, old_value text, new_value text, user_name text,
                        reason text, created_at timestamptz);

                    INSERT INTO quotations VALUES
                        (1, 'Q-1', 'Shared customer', 'ACCEPTED', '2026-12-27', 100, 210),
                        (2, 'Q-2', 'Shared customer', 'ACCEPTED', '2026-12-27', 200, NULL),
                        (3, 'Q-3', 'Draft customer', 'DRAFT', '2026-12-27', 50, NULL);
                    INSERT INTO invoices VALUES
                        (10, 1, 'INV-1', 'OPEN', '2026-11-27', 100, 15, 85, 210),
                        (20, 2, 'INV-2', 'OPEN', '2026-11-27', 200, 30, 170, NULL);
                    ALTER TABLE invoices ADD COLUMN payment_status text DEFAULT 'PARTIAL';
                    INSERT INTO invoice_lines VALUES (10, 8, 2), (10, 2, 1), (20, 4, 4);
                    INSERT INTO invoice_delivery_events VALUES
                        (11, 10, 'DEL-1', '2026-11-27 12:00+00', 'PICKUP'),
                        (21, 20, 'DEL-2', '2026-11-27 13:00+00', 'PICKUP');
                    INSERT INTO invoice_delivery_lines VALUES (11, 2), (11, 1), (21, 4);
                    INSERT INTO customer_account_transactions VALUES
                        (12, 10, 7, 'PAY-1', '2026-11-27 11:00+00', 'CASH', -40, 'PAYMENT'),
                        (22, 20, 7, 'PAY-2', '2026-11-27 12:00+00', 'CARD', -30, 'PAYMENT'),
                        (30, NULL, 7, 'PAY-3', '2026-11-27 13:00+00', 'CARD', -50, 'PAYMENT'),
                        (40, 10, 7, NULL, '2026-11-27 14:00+00', 'ACCOUNT', 85, 'INVOICE_CREDIT');
                    INSERT INTO customer_account_payment_allocations VALUES
                        (12, 10, 40), (22, 20, 30), (30, 10, 15), (30, 20, 35);
                    INSERT INTO quotation_audit_log VALUES
                        (1, 1, 'ISSUED', 'status', 'DRAFT', 'ISSUED', 'Author', NULL, '2026-11-27 10:00+00'),
                        (2, 2, 'ISSUED', 'status', 'DRAFT', 'ISSUED', 'Other', NULL, '2026-11-27 11:00+00');
                    INSERT INTO invoice_audit_log VALUES
                        (1, 10, 'DELIVERY_POSTED', 'delivery_number', NULL, 'DEL-1', 'Driver', NULL, '2026-11-27 12:00+00'),
                        (2, 10, 'PAYMENT_CANCELLED', 'cancelled_document_id', '12', 'CANCELLED', 'Manager', 'Void', '2026-11-27 14:00+00'),
                        (3, 20, 'DELIVERY_CANCELLED', 'cancelled_document_id', '21', 'CANCELLED', 'Other', 'Void', '2026-11-27 15:00+00');
                    """);

            var workspace = ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 1);
            var gson = LanJson.create();
            assertEquals(workspace, gson.fromJson(gson.toJsonTree(workspace), QuotationInvoiceViewService.QuotationWorkspace.class));
            assertEquals("Q-1", workspace.quotation().quotationNumber());
            assertEquals(BigDecimal.valueOf(210), workspace.quotation().usdExchangeRate());
            assertEquals(workspace.quotation().usdExchangeRate(), workspace.invoices().get(0).usdExchangeRate());
            assertEquals(List.of("INV-1"), workspace.invoices().stream().map(row -> row.number()).toList());
            assertEquals(10, workspace.invoices().get(0).ordered());
            assertEquals(3, workspace.invoices().get(0).delivered());
            assertEquals(List.of("DEL-1"), workspace.deliveries().stream().map(row -> row.number()).toList());
            assertEquals(3, workspace.deliveries().get(0).units());
            assertEquals("POSTED", workspace.deliveries().get(0).status());
            assertEquals(List.of("PAY-3", "PAY-1"), workspace.payments().stream().map(row -> row.number()).toList());
            assertEquals(BigDecimal.valueOf(15), workspace.payments().get(0).amount());
            assertFalse(workspace.payments().get(0).directPayment());
            assertTrue(workspace.payments().get(1).directPayment());
            assertEquals("CANCELLED", workspace.payments().get(1).status());
            assertEquals(List.of("Manager", "Driver", "Author"), workspace.audit().stream().map(row -> row.userName()).toList());
            assertEquals("Void", workspace.audit().get(0).reason());

            var other = ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 2);
            assertEquals("CANCELLED", other.deliveries().get(0).status());
            assertEquals(BigDecimal.valueOf(35), other.payments().get(0).amount());
            var draft = ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 3);
            assertTrue(draft.invoices().isEmpty());
            assertTrue(draft.audit().isEmpty());
            assertNull(ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 99));

            assertNull(draft.quotation().paymentStatus());
            assertEquals("PARTIAL", workspace.quotation().paymentStatus());
            assertEquals("ACCEPTED", workspace.quotation().displayStatus());
            statement.execute("UPDATE invoices SET payment_status='PAID', amount_paid=100, balance_due=0, status='PARTIALLY_DELIVERED' WHERE invoice_id=10");
            var partial = ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 1).quotation();
            assertEquals("PARTIALLY_DELIVERED", partial.deliveryStatus());
            assertEquals("ACCEPTED", partial.displayStatus());
            statement.execute("UPDATE invoices SET status='DELIVERED' WHERE invoice_id=10");
            assertEquals("COMPLETED", ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 1).quotation().displayStatus());
            statement.execute("UPDATE invoices SET payment_status='PARTIAL', amount_paid=15, balance_due=85 WHERE invoice_id=10");
            assertEquals("ACCEPTED", ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, 1).quotation().displayStatus());

            LocalDate expired = LocalDate.now().minusDays(1);
            var unissued = assertThrows(SQLException.class, () ->
                    ServerQuotationInvoiceService.validateQuotationInvoicing(connection, 3, "DRAFT", LocalDate.now().plusDays(1)));
            assertEquals("Issue this quotation before accepting it.", unissued.getMessage());
            assertDoesNotThrow(() -> ServerQuotationInvoiceService.validateQuotationInvoicing(
                    connection, 3, "ISSUED", LocalDate.now().plusDays(1)));
            assertDoesNotThrow(() -> ServerQuotationInvoiceService.validateQuotationInvoicing(connection, 3, "ACCEPTED", expired));
            var duplicate = assertThrows(SQLException.class, () ->
                    ServerQuotationInvoiceService.validateQuotationInvoicing(connection, 1, "ACCEPTED", expired));
            assertEquals("This quotation already has an invoice.", duplicate.getMessage());
            assertThrows(SQLException.class, () ->
                    ServerQuotationInvoiceService.validateQuotationInvoicing(connection, 3, "ISSUED", expired));
        }
    }
}
