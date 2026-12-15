package services;

import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.UUID;

final class CustomerCreditHold {
    static final String CODE = "CREDIT_ON_HOLD";
    static final String MESSAGE = "Credit is on hold for this customer account.";

    private CustomerCreditHold() {}

    // Posting paths lock the account first. Read status in a separate statement so
    // a checkout waiting on a concurrent hold sees the status committed by that hold.
    static void requireCreditAvailable(Connection c, int customerId) throws SQLException {
        if (isOnHold(c, customerId)) throw new Rejected();
    }

    static boolean isOnHold(Connection c, int customerId) throws SQLException {
        try (var query = c.prepareStatement("""
                SELECT h.credit_on_hold FROM customer_credit_holds h
                JOIN customer_accounts a ON a.sync_uuid=h.customer_uuid
                WHERE a.customer_id=?
                """)) {
            query.setInt(1, customerId);
            try (var row = query.executeQuery()) {
                return row.next() && row.getBoolean(1);
            }
        }
    }

    static UUID lockEditableAccount(Connection c, int customerId) throws SQLException {
        try (var query = c.prepareStatement("""
                SELECT sync_uuid FROM customer_accounts
                WHERE customer_id=? AND internal_expense_location_id IS NULL
                  AND customer_id=public.canonical_customer_id(customer_id)
                FOR UPDATE
                """)) {
            query.setInt(1, customerId);
            try (var row = query.executeQuery()) {
                return row.next() ? row.getObject(1, UUID.class) : null;
            }
        }
    }

    static boolean set(Connection c, UUID customer, boolean held) throws SQLException {
        try (var update = c.prepareStatement("""
                INSERT INTO customer_credit_holds(customer_uuid,credit_on_hold,updated_at)
                VALUES (?,?,clock_timestamp())
                ON CONFLICT(customer_uuid) DO UPDATE SET credit_on_hold=EXCLUDED.credit_on_hold,
                    updated_at=GREATEST(EXCLUDED.updated_at,customer_credit_holds.updated_at+INTERVAL '1 microsecond')
                WHERE customer_credit_holds.credit_on_hold<>EXCLUDED.credit_on_hold
                """)) {
            update.setObject(1, customer);
            update.setBoolean(2, held);
            return update.executeUpdate() != 0;
        }
    }

    static void applyReference(Connection c, JsonObject row, Timestamp changed) throws SQLException {
        UUID customer = UUID.fromString(row.get("customer_uuid").getAsString());
        boolean held = row.get("credit_on_hold").getAsBoolean();

        // A reference can arrive before the corresponding account is present.
        try (var lock = c.prepareStatement("SELECT 1 FROM customer_accounts WHERE sync_uuid=? FOR UPDATE")) {
            lock.setObject(1, customer);
            lock.execute();
        }
        try (var update = c.prepareStatement("""
                INSERT INTO customer_credit_holds(customer_uuid,credit_on_hold,updated_at)
                VALUES (?,?,?)
                ON CONFLICT(customer_uuid) DO UPDATE SET credit_on_hold=EXCLUDED.credit_on_hold,
                    updated_at=EXCLUDED.updated_at
                WHERE customer_credit_holds.updated_at<EXCLUDED.updated_at
                   OR (customer_credit_holds.updated_at=EXCLUDED.updated_at AND EXCLUDED.credit_on_hold
                       AND NOT customer_credit_holds.credit_on_hold)
                """)) {
            update.setObject(1, customer);
            update.setBoolean(2, held);
            update.setTimestamp(3, changed);
            update.executeUpdate();
        }
    }

    static void carryToSurvivor(Connection c, int sourceId, int targetId) throws SQLException {
        try (var lookup = c.prepareStatement("""
                SELECT target.sync_uuid FROM customer_accounts source
                JOIN customer_credit_holds h ON h.customer_uuid=source.sync_uuid AND h.credit_on_hold
                CROSS JOIN customer_accounts target
                WHERE source.customer_id=? AND target.customer_id=?
                """)) {
            lookup.setInt(1, sourceId);
            lookup.setInt(2, targetId);
            try (var row = lookup.executeQuery()) {
                if (row.next()) set(c, row.getObject(1, UUID.class), true);
            }
        }
    }

    static final class Rejected extends SQLException {
        Rejected() {
            super(MESSAGE);
        }
    }
}
