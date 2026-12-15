package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** Applies invoice delivery quantities to the individual units of the linked production order. */
final class InvoiceCustomOrderDelivery {
    private static final String ALLOCATION = "CUSTOM_ORDER_DELIVERY_APPLIED";

    private InvoiceCustomOrderDelivery() { }

    static void apply(Connection connection, long invoiceId) throws SQLException {
        LinkedOrder order = lockLinkedOrder(connection, invoiceId);
        if (order == null) return;
        // Quotation conversion expands each custom invoice line into one order row per unit,
        // in quotation line order. Stock and other non-custom invoice lines use no order rows.
        var deliveries = new LinkedHashMap<Delivery, List<LineQuantity>>();
        try (var query = connection.prepareStatement("""
                WITH custom_lines AS (
                    SELECT invoice_line_id, quantity_invoiced,
                           SUM(quantity_invoiced) OVER (ORDER BY sort_order, quotation_line_id) - quantity_invoiced AS item_offset
                    FROM invoice_lines WHERE invoice_id = ? AND custom_configuration IS NOT NULL
                ), active AS (
                    SELECT e.invoice_delivery_event_id, e.delivery_number, e.delivery_notes, l.invoice_line_id,
                           SUM(SUM(l.quantity_delivered)) OVER (
                               PARTITION BY l.invoice_line_id ORDER BY e.invoice_delivery_event_id
                           ) AS delivered_total
                    FROM custom_lines cl
                    JOIN invoice_delivery_lines l ON l.invoice_line_id = cl.invoice_line_id
                    JOIN invoice_delivery_events e ON e.invoice_delivery_event_id = l.invoice_delivery_event_id
                    WHERE e.invoice_id = ? AND NOT EXISTS (
                        SELECT 1 FROM invoice_audit_log a WHERE a.invoice_id = e.invoice_id
                          AND a.action_type = 'DELIVERY_CANCELLED' AND a.field_name = 'cancelled_document_id'
                          AND a.old_value = e.invoice_delivery_event_id::text
                    )
                    GROUP BY e.invoice_delivery_event_id, l.invoice_line_id
                )
                SELECT a.delivery_number, a.delivery_notes,
                       cl.item_offset, cl.quantity_invoiced, a.delivered_total
                FROM active a JOIN custom_lines cl USING (invoice_line_id)
                WHERE NOT EXISTS (
                    SELECT 1 FROM invoice_audit_log applied
                    WHERE applied.invoice_id = ? AND applied.action_type = ?
                      AND applied.new_value = a.delivery_number
                )
                ORDER BY a.invoice_delivery_event_id, cl.item_offset
                """)) {
            query.setLong(1, invoiceId);
            query.setLong(2, invoiceId);
            query.setLong(3, invoiceId);
            query.setString(4, ALLOCATION);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var delivery = new Delivery(rows.getString(1), rows.getString(2));
                    deliveries.computeIfAbsent(delivery, ignored -> new ArrayList<>())
                            .add(new LineQuantity(rows.getLong(3), rows.getInt(4), rows.getInt(5)));
                }
            }
        }
        for (var entry : deliveries.entrySet()) {
            var delivery = entry.getKey();
            var previousStatuses = new JsonObject();
            var unitIds = new ArrayList<Long>();
            for (var line : entry.getValue()) selectUnits(connection, order.id(), line, unitIds, previousStatuses);
            String reason = "Invoice delivery " + delivery.number();
            if (!previousStatuses.isEmpty()) {
                String notes = delivery.notes() == null || delivery.notes().isBlank()
                        ? reason : reason + "\n" + delivery.notes();
                LanCustomOrderWorkflowService.deliver(connection, order.id(), unitIds, notes, order.locationId(),
                        actorId(), ServerRequestIdentity.userName(), ServerRequestIdentity.deviceId(),
                        ServerRequestIdentity.deviceName(), false);
            }
            // Keep a durable record of exactly which units changed, including their prior call status.
            QuotationInvoiceAuditService.recordInvoiceAudit(connection, invoiceId, ALLOCATION,
                    "delivery_number", previousStatuses, delivery.number(), reason);
        }
    }

    private static void selectUnits(Connection connection, long orderId, LineQuantity line,
            List<Long> unitIds, JsonObject previousStatuses)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT custom_order_line_id, sync_uuid, delivery_status
                FROM custom_order_lines
                WHERE custom_order_id = ? AND sort_order > ? AND sort_order <= ? AND return_status <> 'FULL'
                ORDER BY (delivery_status = 'DELIVERED') DESC, (production_status = 'READY') DESC, sort_order
                FOR UPDATE
                """)) {
            query.setLong(1, orderId);
            query.setLong(2, line.offset());
            query.setLong(3, line.offset() + line.ordered());
            int units = 0;
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    String status = rows.getString(3);
                    if (++units <= line.delivered() && !"DELIVERED".equals(status)) {
                        unitIds.add(rows.getLong(1));
                        previousStatuses.addProperty(rows.getString(2), status);
                    }
                }
            }
            if (units != line.ordered() || line.delivered() > units) {
                throw new SQLException("The linked custom order quantities do not match this invoice line.", "22023");
            }
        }
    }

    static void reverse(Connection connection, long invoiceId, long eventId, String reason) throws SQLException {
        LinkedOrder order = lockLinkedOrder(connection, invoiceId);
        if (order == null) return;
        JsonObject previousStatuses;
        try (var query = connection.prepareStatement("""
                SELECT a.old_value
                FROM invoice_delivery_events e JOIN invoice_audit_log a ON a.invoice_id = e.invoice_id
                WHERE e.invoice_id = ? AND a.action_type = ? AND a.new_value = e.delivery_number
                  AND e.invoice_delivery_event_id = ?
                """)) {
            query.setLong(1, invoiceId);
            query.setString(2, ALLOCATION);
            query.setLong(3, eventId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return;
                previousStatuses = JsonParser.parseString(rows.getString(1)).getAsJsonObject();
            }
        }
        if (previousStatuses.isEmpty()) return;
        var restored = new LinkedHashMap<UUID, String>();
        previousStatuses.entrySet().forEach(unit -> restored.put(UUID.fromString(unit.getKey()), unit.getValue().getAsString()));
        LanCustomOrderWorkflowService.reverseInvoiceDelivery(connection, order.id(), restored, reason,
                actorId(), ServerRequestIdentity.userName(), ServerRequestIdentity.deviceId(), ServerRequestIdentity.deviceName());
    }

    private static LinkedOrder lockLinkedOrder(Connection connection, long invoiceId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT o.custom_order_id, o.location_id
                FROM invoices i JOIN custom_orders o ON o.custom_order_id = i.linked_custom_order_id
                WHERE i.invoice_id = ? AND o.source_invoice_id = i.invoice_id AND o.invoice_billed
                FOR UPDATE OF o
                """)) {
            query.setLong(1, invoiceId);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new LinkedOrder(rows.getLong(1), rows.getInt(2)) : null;
            }
        }
    }

    private static int actorId() throws SQLException {
        Integer id = ServerRequestIdentity.userId();
        if (id == null) throw new SQLException("An employee is required to update the linked custom order.", "22023");
        return id;
    }

    private record LinkedOrder(long id, int locationId) { }
    private record Delivery(String number, String notes) { }
    private record LineQuantity(long offset, int ordered, int delivered) { }
}
