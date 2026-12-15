package services;

import data.DB;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class QuotationExpiry implements AutoCloseable {
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "quotation-expiry");
        thread.setDaemon(true);
        return thread;
    });

    void start() {
        worker.scheduleWithFixedDelay(this::runSafely, 0, 1, TimeUnit.MINUTES);
    }

    private void runSafely() {
        try {
            if (ServerRoleGuard.state() != ServerRoleGuard.State.PRIMARY) return;
            try (Connection connection = DB.getConnection()) {
                expireIssued(connection, LocalDate.now());
            }
        } catch (Exception ex) {
            System.err.println("Quotation expiry failed: " + ex.getMessage());
        }
    }

    // Cover the interval between midnight and the next sweep, including stale register actions.
    static String effectiveStatus(String status, LocalDate validUntil) {
        return "ISSUED".equals(status) && validUntil != null && validUntil.isBefore(LocalDate.now())
                ? "EXPIRED" : status;
    }

    // One atomic statement. Only rows actually transitioned generate history and sync events.
    static int expireIssued(Connection connection, LocalDate today) throws SQLException {
        try (var statement = connection.prepareStatement("""
                WITH expired AS (
                    UPDATE quotations SET status = 'EXPIRED', updated_at = CURRENT_TIMESTAMP
                    WHERE status = 'ISSUED' AND valid_until < ?
                    RETURNING quotation_id, location_id, valid_until
                ), history AS (
                    INSERT INTO quotation_status_history (quotation_id, old_status, new_status, reason, user_name)
                    SELECT quotation_id, 'ISSUED', 'EXPIRED', 'Valid until ' || valid_until, 'System'
                    FROM expired
                    RETURNING quotation_id, old_status, new_status, reason, user_name
                ), audit AS (
                    INSERT INTO quotation_audit_log
                        (quotation_id, action_type, field_name, old_value, new_value, reason, user_name)
                    SELECT quotation_id, 'STATUS_CHANGE', 'status', old_status, new_status, reason, user_name
                    FROM history
                )
                INSERT INTO sync_outbox (event_type, location_id, origin_location_id, payload)
                SELECT 'QUOTATION_STATUS_CHANGED', location_id, location_id,
                       jsonb_build_object('quotation_id', quotation_id, 'status', 'EXPIRED')
                FROM expired
                """)) {
            statement.setObject(1, today);
            return statement.executeUpdate();
        }
    }

    @Override public void close() {
        worker.shutdownNow();
    }
}
