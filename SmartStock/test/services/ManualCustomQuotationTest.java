package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ManualCustomQuotationTest {
    private static final BigDecimal PRICE = new BigDecimal("110");

    @Test
    void manualCustomLineAcceptsAnEnteredPriceAndRejectsCatalogVariants() {
        assertDoesNotThrow(() -> LanApiServer.validateManualCustomQuotationLine(manualLine("Custom banner", null)));
        var missingName = assertThrows(Exception.class,
                () -> LanApiServer.validateManualCustomQuotationLine(manualLine("", null)));
        var unexpectedVariant = assertThrows(Exception.class,
                () -> LanApiServer.validateManualCustomQuotationLine(manualLine("Custom banner", 1L)));
        assertEquals("Enter a valid manual item name, quantity, and non-negative fixed price.", missingName.getMessage());
        assertEquals(missingName.getMessage(), unexpectedVariant.getMessage());
    }

    @Test
    @EnabledIfSystemProperty(named = "smartstock.test.manualQuotationDatabase",
            matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/manual_quotation_test")
    void customItemsReachTheInvoiceAndSupportPartialDelivery() throws Exception {
        var url = System.getProperty("smartstock.test.manualQuotationDatabase");
        try (var connection = DriverManager.getConnection(url, "postgres", "");
             var statement = connection.createStatement()) {
            SchemaContractService.installLocalBaseline(connection);
            connection.setAutoCommit(false);
            statement.execute("""
                    INSERT INTO locations(location_id, name) VALUES (991, 'Test store');
                    INSERT INTO users(user_id, username, full_name, role_id) VALUES (991, 'manual-test', 'Test Operator', 1);
                    INSERT INTO devices(device_id, installation_id, last_store_id, is_approved, allow_orders)
                        VALUES ('00000000-0000-0000-0000-000000000991', 'manual-quotation-test', 991, true, true);
                    INSERT INTO company_customization(location_id) VALUES (991);
                    INSERT INTO customer_accounts(customer_id, name) VALUES (991, 'Test Customer');
                    """);
            ServerRequestIdentity.bind(991, 991, "Test store", "Test Operator",
                    "00000000-0000-0000-0000-000000000991", "Test register");
            try {
                var expires = LocalDate.now().plusDays(30);
                var ordinary = new ServerQuotationInvoiceService.QuotationLineInput(null, "Delivery fee", null, 1,
                        BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO, "PICKUP", null, null, null, null, null, null);
                var quote = ServerQuotationInvoiceService.createQuotation(connection, 991, expires, null, "",
                        List.of(manualLine("Banner", null), ordinary));
                ServerQuotationInvoiceService.issueQuotation(connection, quote.quotationId());
                ServerQuotationInvoiceService.updateDraftQuotation(connection, quote.quotationId(), 991, expires, null, "",
                        List.of(manualLine("Custom banner", null), ordinary));
                var invoice = ServerQuotationInvoiceService.acceptQuotation(connection, quote.quotationId());
                assertNotNull(invoice.customOrderId());
                try (var rows = statement.executeQuery("""
                        SELECT item_name, quantity_invoiced, unit_price, custom_item_id, custom_configuration IS NOT NULL
                        FROM invoice_lines WHERE invoice_id = %d ORDER BY sort_order
                        """.formatted(invoice.invoiceId()))) {
                    assertTrue(rows.next());
                    assertEquals("Custom banner", rows.getString(1));
                    assertEquals(2, rows.getInt(2));
                    assertEquals(0, PRICE.compareTo(rows.getBigDecimal(3)));
                    assertNull(rows.getObject(4));
                    assertTrue(rows.getBoolean(5));
                    assertTrue(rows.next());
                    assertEquals("Delivery fee", rows.getString(1));
                    assertFalse(rows.getBoolean(5));
                    assertFalse(rows.next());
                }
                try (var rows = statement.executeQuery("""
                        SELECT l.item_name, l.custom_item_id, l.item_size, l.item_color, l.order_instructions,
                               o.invoice_billed, r.custom_order_inventory_reservation_id
                        FROM custom_order_lines l JOIN custom_orders o USING (custom_order_id)
                        LEFT JOIN custom_order_inventory_reservations r USING (custom_order_line_id)
                        WHERE o.custom_order_id = %d
                        """.formatted(invoice.customOrderId()))) {
                    for (int i = 0; i < 2; i++) {
                        assertTrue(rows.next());
                        assertEquals("Custom banner", rows.getString(1));
                        assertNull(rows.getObject(2));
                        assertEquals("Large", rows.getString(3));
                        assertEquals("Blue", rows.getString(4));
                        assertEquals("Use eyelets", rows.getString(5));
                        assertTrue(rows.getBoolean(6));
                        assertNull(rows.getObject(7));
                    }
                    assertFalse(rows.next());
                }
                verifyCatalogItemPartialDelivery(connection, expires);
            } finally {
                ServerRequestIdentity.clear();
                connection.rollback();
            }
        }
    }

    private static void verifyCatalogItemPartialDelivery(Connection connection, LocalDate expires) throws Exception {
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    INSERT INTO custom_order_items(custom_item_id, item_name, product_type, pricing_type, fixed_price)
                    VALUES (991, 'Customer item', 'SERVICE', 'FIXED', 110)
                    """);
        }
        var custom = new ServerQuotationInvoiceService.CustomLineInput(991L, null, null, "FIXED",
                null, null, null, null, null, PRICE, null, null, List.of(), null, null);
        var line = new ServerQuotationInvoiceService.QuotationLineInput(null, "Customer item", null, 50, PRICE, PRICE,
                BigDecimal.ZERO, "PICKUP", null, null, null, null, null, custom);
        var otherCustomLine = new ServerQuotationInvoiceService.QuotationLineInput(null, "Customer item", null, 50, PRICE, PRICE,
                BigDecimal.ZERO, "PICKUP", null, null, null, null, null, custom);
        var fee = new ServerQuotationInvoiceService.QuotationLineInput(null, "Delivery fee", null, 1, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.ZERO, "PICKUP", null, null, null, null, null, null);
        var quote = ServerQuotationInvoiceService.createQuotation(connection, 991, expires, null, "", List.of(line, fee, otherCustomLine));
        ServerQuotationInvoiceService.issueQuotation(connection, quote.quotationId());
        var invoice = ServerQuotationInvoiceService.acceptQuotation(connection, quote.quotationId());
        long invoiceId = invoice.invoiceId();

        var lines = ServerQuotationInvoiceViewService.listDeliverableLines(connection, invoiceId);
        assertEquals(3, lines.size());
        var deliverable = lines.get(0);
        var other = lines.get(2);
        assertNull(deliverable.productId());
        assertEquals(50, deliverable.remaining());

        var firstNote = ServerQuotationInvoiceService.postDelivery(connection, invoiceId, "PICKUP", null, null,
                List.of(new ServerQuotationInvoiceService.DeliveryLineInput(deliverable.invoiceLineId(), 25)));
        var remaining = ServerQuotationInvoiceViewService.listDeliverableLines(connection, invoiceId);
        assertEquals(25, remaining.get(0).quantityDelivered());
        assertEquals(25, remaining.get(0).remaining());
        assertDeliveryCounts(connection, invoice.customOrderId(), 25, 0, "IN_PROGRESS");

        ServerQuotationInvoiceService.postDelivery(connection, invoiceId, "PICKUP", null, null,
                List.of(new ServerQuotationInvoiceService.DeliveryLineInput(deliverable.invoiceLineId(), 25),
                        new ServerQuotationInvoiceService.DeliveryLineInput(lines.get(1).invoiceLineId(), 1),
                        new ServerQuotationInvoiceService.DeliveryLineInput(other.invoiceLineId(), 50)));
        assertTrue(ServerQuotationInvoiceViewService.listDeliverableLines(connection, invoiceId).isEmpty());
        assertDeliveryCounts(connection, invoice.customOrderId(), 50, 50, "DELIVERED");

        InvoiceCancellationService.cancelDelivery(connection, firstNote.deliveryEventId(), "Void first dispatch");
        assertDeliveryCounts(connection, invoice.customOrderId(), 25, 50, "READY");
        var reopened = ServerQuotationInvoiceViewService.listDeliverableLines(connection, invoiceId);
        assertEquals(1, reopened.size());
        assertEquals(25, reopened.get(0).remaining());
        ServerQuotationInvoiceService.postDelivery(connection, invoiceId, "PICKUP", null, null,
                List.of(new ServerQuotationInvoiceService.DeliveryLineInput(deliverable.invoiceLineId(), 25)));
        assertDeliveryCounts(connection, invoice.customOrderId(), 50, 50, "DELIVERED");
    }

    private static void assertDeliveryCounts(Connection connection, long orderId, int firstDelivered,
            int secondDelivered, String orderStatus) throws Exception {
        try (var statement = connection.prepareStatement("""
                SELECT COUNT(*) FILTER (WHERE l.sort_order <= 50 AND l.delivery_status = 'DELIVERED'),
                       COUNT(*) FILTER (WHERE l.sort_order <= 50 AND l.delivery_status = 'PENDING'),
                       COUNT(*) FILTER (WHERE l.sort_order > 50 AND l.delivery_status = 'DELIVERED'),
                       COUNT(*) FILTER (WHERE l.sort_order > 50 AND l.delivery_status = 'PENDING'), o.status
                FROM custom_orders o JOIN custom_order_lines l USING (custom_order_id)
                WHERE o.custom_order_id = ? GROUP BY o.status
                """)) {
            statement.setLong(1, orderId);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(firstDelivered, rows.getInt(1));
                assertEquals(50 - firstDelivered, rows.getInt(2));
                assertEquals(secondDelivered, rows.getInt(3));
                assertEquals(50 - secondDelivered, rows.getInt(4));
                assertEquals(orderStatus, rows.getString(5));
            }
        }
    }

    private static ServerQuotationInvoiceService.QuotationLineInput manualLine(String name, Long variant) {
        var custom = new ServerQuotationInvoiceService.CustomLineInput(null, variant, null, "FIXED",
                null, null, null, null, null, PRICE, null, "Use eyelets", List.of(), "Large", "Blue");
        return new ServerQuotationInvoiceService.QuotationLineInput(null, name, null, 2, PRICE, PRICE,
                BigDecimal.ZERO, "PICKUP", null, null, null, null, null, custom);
    }
}
