package services;

import java.sql.DriverManager;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class QuotationExpiryTest {
    @Test void validThroughTheLastDayAndOnlyIssuedQuotesExpire() {
        LocalDate today = LocalDate.now();
        assertEquals("ISSUED", QuotationExpiry.effectiveStatus("ISSUED", today));
        assertEquals("ISSUED", QuotationExpiry.effectiveStatus("ISSUED", today.plusDays(1)));
        assertEquals("ISSUED", QuotationExpiry.effectiveStatus("ISSUED", null));
        assertEquals("EXPIRED", QuotationExpiry.effectiveStatus("ISSUED", today.minusDays(1)));
        for (String status : new String[]{"DRAFT", "ACCEPTED", "CANCELLED", "SUPERSEDED", "EXPIRED"}) {
            assertEquals(status, QuotationExpiry.effectiveStatus(status, today.minusDays(1)));
        }
    }

    @Test void sweepRecordsEachTransitionOnce() throws Exception {
        String url = System.getProperty("smartstock.test.jdbc", "");
        assumeTrue(!url.isBlank());
        try (var connection = DriverManager.getConnection(url, System.getProperty("smartstock.test.dbUser", ""),
                System.getProperty("smartstock.test.dbPassword", "")); var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TEMP TABLE quotations (quotation_id bigint, location_id int, status text,
                        valid_until date, updated_at timestamptz);
                    CREATE TEMP TABLE quotation_status_history (quotation_id bigint, old_status text,
                        new_status text, reason text, user_name text);
                    CREATE TEMP TABLE quotation_audit_log (quotation_id bigint, action_type text,
                        field_name text, old_value text, new_value text, reason text, user_name text);
                    CREATE TEMP TABLE sync_outbox (event_type text, location_id int, origin_location_id int, payload jsonb);
                    INSERT INTO quotations VALUES
                        (1, 7, 'ISSUED', '2026-12-11'), (2, 7, 'ISSUED', '2026-12-12'),
                        (3, 7, 'ISSUED', '2026-12-13'), (4, 7, 'DRAFT', '2026-12-11'),
                        (5, 7, 'ACCEPTED', '2026-12-11'), (6, 7, 'CANCELLED', '2026-12-11');
                    """);
            LocalDate today = LocalDate.of(2026, 12, 12);
            assertEquals(1, QuotationExpiry.expireIssued(connection, today));
            assertEquals(0, QuotationExpiry.expireIssued(connection, today));
            try (var rows = sql.executeQuery("""
                    SELECT string_agg(status, ',' ORDER BY quotation_id),
                           (SELECT count(*) FROM quotation_status_history),
                           (SELECT count(*) FROM quotation_audit_log),
                           (SELECT count(*) FROM sync_outbox WHERE location_id = 7
                               AND payload = '{"quotation_id":1,"status":"EXPIRED"}'::jsonb)
                    FROM quotations
                    """)) {
                assertTrue(rows.next());
                assertEquals("EXPIRED,ISSUED,ISSUED,DRAFT,ACCEPTED,CANCELLED", rows.getString(1));
                for (int column = 2; column <= 4; column++) assertEquals(1, rows.getInt(column));
            }
            assertEquals(1, QuotationExpiry.expireIssued(connection, today.plusDays(1)));
        }
    }
}
