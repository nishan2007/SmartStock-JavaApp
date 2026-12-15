package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "smartstock.test.usdDatabase", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/sales_document_usd_test")
class SalesDocumentUsdDatabaseTest {
    @Test void invoiceInheritsUpdatedQuotationRateAndPreservesGydLedgerAmounts() throws Exception {
        try (var conn = DriverManager.getConnection(System.getProperty("smartstock.test.usdDatabase"), "postgres", "");
             var statement = conn.createStatement()) {
            SchemaContractService.installLocalBaseline(conn);
            statement.execute("""
                    INSERT INTO locations(location_id, name) VALUES (991, 'Currency test store');
                    INSERT INTO users(user_id, username, full_name, role_id) VALUES (991, 'usd-test', 'Test Operator', 1);
                    INSERT INTO company_customization(location_id) VALUES (991);
                    INSERT INTO customer_accounts(customer_id, name, credit_limit) VALUES (991, 'Test Customer', 10000);
                    """);
            conn.setAutoCommit(false);
            ServerRequestIdentity.bind(991, 991, "Currency test store", "Test Operator",
                    "00000000-0000-0000-0000-000000000991", "Test register");
            try {
                BigDecimal price = new BigDecimal("420");
                var lines = List.of(new ServerQuotationInvoiceService.QuotationLineInput(null, "Sticker", null, 1,
                        price, price, BigDecimal.ZERO, "PICKUP", null, null, null, null, null, null));
                LocalDate expires = LocalDate.now().plusDays(30);
                var quote = ServerQuotationInvoiceService.createQuotation(conn, 991, expires, null, "", lines,
                        new BigDecimal("205"));
                var rate = new BigDecimal("210");
                ServerQuotationInvoiceService.updateDraftQuotation(conn, quote.quotationId(), 991, expires, null, "",
                        lines, true, rate);
                ServerQuotationInvoiceService.updateDraftQuotation(conn, quote.quotationId(), 991, expires, null, "", lines);
                var rejection = assertThrows(SQLException.class,
                        () -> ServerQuotationInvoiceService.acceptQuotation(conn, quote.quotationId()));
                assertEquals("Issue this quotation before accepting it.", rejection.getMessage());
                assertTrue(ServerQuotationInvoiceViewService.loadQuotationWorkspace(conn, quote.quotationId()).invoices().isEmpty());
                ServerQuotationInvoiceService.issueQuotation(conn, quote.quotationId());
                assertEquals("ISSUED", ServerQuotationInvoiceViewService.loadQuotationWorkspace(conn, quote.quotationId()).quotation().status());
                var invoice = ServerQuotationInvoiceService.acceptQuotation(conn, quote.quotationId());
                var workspace = ServerQuotationInvoiceViewService.loadQuotationWorkspace(conn, quote.quotationId());
                assertEquals(0, rate.compareTo(workspace.quotation().usdExchangeRate()));
                assertEquals(invoice.invoiceId(), workspace.invoices().get(0).id());
                assertEquals(0, rate.compareTo(workspace.invoices().get(0).usdExchangeRate()));
                assertEquals("USD 2.00", utils.SalesDocumentCurrency.format(workspace.invoices().get(0).balance(), rate));

                var receipt = ServerQuotationInvoiceService.recordPayment(conn, invoice.invoiceId(), rate, "CARD", "test-card");
                assertNotNull(receipt);
                workspace = ServerQuotationInvoiceViewService.loadQuotationWorkspace(conn, quote.quotationId());
                assertEquals(0, rate.compareTo(workspace.invoices().get(0).paid()));
                assertEquals(0, rate.compareTo(workspace.invoices().get(0).balance()));
                assertEquals(0, rate.compareTo(workspace.payments().get(0).amount()));
            } finally {
                ServerRequestIdentity.clear();
                conn.rollback();
            }
        }
    }
}
