package services;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;

/** The signed, non-cash company-use expense attached to an internal custom order. */
final class CustomOrderStoreExpense {
    static final String METHOD = "STORE_EXPENSE";
    private CustomOrderStoreExpense() {}

    record Authorization(String representative, byte[] signature) {}

    static void post(Connection c, long orderId, String orderNumber,
                     ServerCustomOrderDataService.OrderSaveRequest order, Authorization authorization) throws SQLException {
        try (var ps = c.prepareStatement("""
                INSERT INTO expenses(location_id, expense_date, category, payee, description, amount, payment_method,
                    payment_reference, source_type, source_id, created_by_user_id, created_by_name,
                    representative_name, signature_png)
                SELECT l.location_id, (CURRENT_TIMESTAMP AT TIME ZONE l.timezone)::date, 'Company Use', ?, ?, ?,
                    'STORE_EXPENSE', ?, 'CUSTOM_ORDER_STORE_EXPENSE', ?, ?, ?, ?, ?
                FROM locations l WHERE l.location_id=?
                """)) {
            ps.setString(1, order.customerName());
            ps.setString(2, "Custom order " + orderNumber);
            ps.setBigDecimal(3, order.total());
            ps.setString(4, orderNumber);
            ps.setString(5, Long.toString(orderId));
            ps.setInt(6, order.takenByUserId());
            ps.setString(7, order.takenByName());
            ps.setString(8, authorization.representative());
            ps.setBytes(9, authorization.signature());
            ps.setInt(10, order.locationId());
            if (ps.executeUpdate() != 1) throw new SQLException("The store expense could not be posted.");
        }
        SyncOutboxService.recordEvent(c, "CUSTOM_ORDER_STORE_EXPENSE_POSTED",
                Map.of("custom_order_id", orderId, "amount", order.total()),
                order.locationId(), order.deviceId(), order.takenByUserId());
    }

    static void reduce(Connection c, long orderId, int location, BigDecimal amount,
                       int actor, String device) throws SQLException {
        try (var ps = c.prepareStatement("""
                UPDATE expenses SET amount=?, updated_at=CURRENT_TIMESTAMP
                WHERE source_type='CUSTOM_ORDER_STORE_EXPENSE' AND source_id=? AND location_id=?
                """)) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, Long.toString(orderId));
            ps.setInt(3, location);
            if (ps.executeUpdate() != 1) throw new SQLException("The linked store expense was not found.");
        }
        SyncOutboxService.recordEvent(c, "CUSTOM_ORDER_STORE_EXPENSE_ADJUSTED",
                Map.of("custom_order_id", orderId, "amount", amount), location, device, actor);
    }
}
