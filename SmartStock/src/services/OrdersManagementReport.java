package services;

import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.*;
import static services.LanOrdersDashboardService.*;

/** Current order snapshot plus the selected period and the preceding equal number of days. */
public record OrdersManagementReport(LocalDate today, LocalDate start, LocalDate end, List<Job> jobs,
        List<ExceptionRow> exceptions, List<AuditRow> audit, int yesterdayDelta, int periodDelta) {
    public record Job(long id, String number, String customer, String staff, String status, String stage,
                      LocalDate created, LocalDate due, LocalDate finished, LocalDate ready, LocalDate stageSince,
                      LocalDate delivered, boolean pending, BigDecimal value, BigDecimal paid, BigDecimal balance,
                      int extensions, boolean onAccount, Integer staffId) {
        public boolean active() { return !status.equals("DELIVERED") && !status.equals("CANCELLED"); }
        public boolean unfinished() { return active() && !status.equals("READY") && !status.equals("COMPLETED"); }
    }

    public static OrdersManagementReport load(Connection c, int store, ZoneId zone, LocalDate start, LocalDate end)
            throws SQLException {
        LocalDate today = LocalDate.now(zone);
        long days = end.toEpochDay() - start.toEpochDay() + 1;
        if (days < 1 || days > 366 || end.isAfter(today)) throw new SQLException("Select 1 to 366 days through today.");
        LocalDate since = start.minusDays(days);
        if (days==1) since=start.minusDays(6); // Single-day reports show a seven-day trend.
        Timestamp cutoff=Timestamp.from(since.atStartOfDay(zone).toInstant());
        List<Job> jobs = new ArrayList<>();
        // Use the latest transition out of unfinished work. Moving from completed to ready
        // or delivering a ready order should not count a second completion.
        String sql = """
            SELECT o.custom_order_id,o.order_number,o.customer_name,COALESCE(o.assigned_to_name,''),o.display_status,
                   l.stages,o.created_at,o.due_date,
                   CASE WHEN o.display_status IN ('READY','COMPLETED','DELIVERED')
                        THEN COALESCE(h.finished,o.completed_at,h.ready,o.delivered_at,
                            CASE WHEN o.display_status='DELIVERED' THEN o.display_delivered_at END) END,
                   h.ready,l.changed,CASE WHEN o.display_status='DELIVERED' THEN o.display_delivered_at END,
                   o.pricing_state='PENDING',o.total_amount,o.amount_paid,o.balance_due,
                   CASE WHEN o.display_status NOT IN ('CANCELLED','DELIVERED') THEN
                     (SELECT count(*) FROM custom_order_audit_log a WHERE a.custom_order_id=o.custom_order_id
                      AND a.field_name='due_date' AND a.old_value ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'
                      AND a.new_value ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$' AND a.new_value>a.old_value) ELSE 0 END,
                   o.payment_method='ACCOUNT',o.assigned_to_user_id
            FROM %s o
            LEFT JOIN LATERAL (
                SELECT string_agg(DISTINCT production_status,',') stages,max(production_updated_at) changed
                FROM custom_order_lines WHERE custom_order_id=o.custom_order_id AND return_status IS DISTINCT FROM 'FULL'
            ) l ON o.display_status NOT IN ('CANCELLED','DELIVERED')
            LEFT JOIN LATERAL (
                SELECT max(created_at) FILTER (WHERE new_status IN ('COMPLETED','READY','DELIVERED')
                    AND COALESCE(old_status,'') NOT IN ('COMPLETED','READY','DELIVERED')) finished,
                    max(created_at) FILTER (WHERE new_status='READY') ready
                FROM custom_order_status_history WHERE custom_order_id=o.custom_order_id
            ) h ON true
            WHERE o.location_id=? AND o.order_type='CUSTOM' AND
                (o.display_status NOT IN ('CANCELLED','DELIVERED') OR o.created_at>=? OR o.display_delivered_at>=?
                 OR (o.display_status='DELIVERED' AND (o.balance_due>0 OR o.pricing_state='PENDING')))
            ORDER BY o.due_date NULLS LAST,o.custom_order_id
            """.formatted(LanCustomOrderWorkflowService.ORDERS_WITH_DELIVERY_STATUS);
        try (var p=c.prepareStatement(sql)) {
            p.setInt(1,store);
            p.setTimestamp(2,cutoff);
            p.setTimestamp(3,cutoff);
            try (var r=p.executeQuery()) {
                while (r.next()) jobs.add(new Job(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),
                        r.getString(5),CustomOrderProductionStages.summarize(r.getString(6)),day(r,7,zone),
                        r.getObject(8,LocalDate.class),day(r,9,zone),day(r,10,zone),day(r,11,zone),day(r,12,zone),
                        r.getBoolean(13),r.getBigDecimal(14),r.getBigDecimal(15),r.getBigDecimal(16).max(BigDecimal.ZERO),r.getInt(17),
                        r.getBoolean(18),r.getObject(19,Integer.class)));
            }
        }
        Timestamp from=Timestamp.from(start.atStartOfDay(zone).toInstant());
        Timestamp until=Timestamp.from(end.plusDays(1).atStartOfDay(zone).toInstant());
        List<ExceptionRow> exceptions=new ArrayList<>();
        try (var p=c.prepareStatement("""
                SELECT p.created_at,'REFUND',o.order_number,o.customer_name,p.payment_amount,p.taken_by_name,
                       COALESCE(p.void_reason,p.payment_reference)
                FROM custom_order_payments p JOIN custom_orders o USING(custom_order_id)
                WHERE o.location_id=? AND o.order_type='CUSTOM' AND p.payment_action='REFUND'
                  AND p.created_at>=? AND p.created_at<?
                UNION ALL SELECT cancelled_at,'CANCELLED',order_number,customer_name,total_amount,cancelled_by_name,cancellation_reason
                FROM custom_orders WHERE location_id=? AND order_type='CUSTOM' AND status='CANCELLED'
                  AND cancelled_at>=? AND cancelled_at<? ORDER BY 1 DESC
                """)) {
            for (int i : new int[]{1,4}) {
                p.setInt(i,store); p.setTimestamp(i+1,from); p.setTimestamp(i+2,until);
            }
            try (var r=p.executeQuery()) {
                while(r.next()) exceptions.add(new ExceptionRow(r.getTimestamp(1).getTime(),r.getString(2),r.getString(3),
                        r.getString(4),r.getBigDecimal(5),r.getString(6),r.getString(7)));
            }
        }
        List<AuditRow> audit=new ArrayList<>();
        try (var p=c.prepareStatement("""
                SELECT a.created_at,o.order_number,a.action_type,a.field_name,a.old_value,a.new_value,a.user_name,
                       COALESCE(a.device_name,a.device_id),a.reason
                FROM custom_order_audit_log a JOIN custom_orders o USING(custom_order_id)
                WHERE o.location_id=? AND o.order_type='CUSTOM' AND a.created_at>=? AND a.created_at<?
                ORDER BY a.created_at DESC LIMIT 150
                """)) {
            p.setInt(1,store); p.setTimestamp(2,from); p.setTimestamp(3,until);
            try (var r=p.executeQuery()) {
                while(r.next()) audit.add(new AuditRow(r.getTimestamp(1).getTime(),r.getString(2),r.getString(3),
                        r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9)));
            }
        }
        Timestamp midnight=Timestamp.from(today.atStartOfDay(zone).toInstant());
        Timestamp yesterday=Timestamp.from(today.minusDays(1).atStartOfDay(zone).toInstant());
        return new OrdersManagementReport(today,start,end,jobs,exceptions,audit,
                backlogChange(c,store,yesterday,midnight),backlogChange(c,store,from,until));
    }

    // Each new order enters production once. Count crossings in both directions so
    // cancellations and reopenings affect the backlog, but delivery after readiness does not.
    private static int backlogChange(Connection c,int store,Timestamp from,Timestamp until) throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT (SELECT count(*) FROM custom_orders WHERE location_id=? AND order_type='CUSTOM'
                        AND created_at>=? AND created_at<?) +
                    COALESCE(sum(
                        CASE WHEN h.new_status IN ('NEW','ASSIGNED','IN_PROGRESS') THEN 1 ELSE 0 END -
                        CASE WHEN COALESCE(NULLIF(h.old_status,''),'NEW') IN ('NEW','ASSIGNED','IN_PROGRESS') THEN 1 ELSE 0 END
                    ),0)
                FROM custom_order_status_history h JOIN custom_orders o USING(custom_order_id)
                WHERE o.location_id=? AND o.order_type='CUSTOM' AND h.created_at>=? AND h.created_at<?
                """)) {
            for(int i:new int[]{1,4}) {
                p.setInt(i,store); p.setTimestamp(i+1,from); p.setTimestamp(i+2,until);
            }
            try(var r=p.executeQuery()) { r.next(); return r.getInt(1); }
        }
    }

    private static LocalDate day(ResultSet r,int column,ZoneId zone) throws SQLException {
        Timestamp t=r.getTimestamp(column);
        return t==null ? null : t.toInstant().atZone(zone).toLocalDate();
    }
}
