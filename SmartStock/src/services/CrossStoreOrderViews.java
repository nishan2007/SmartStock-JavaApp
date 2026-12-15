package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import data.DB;
import data.DatabaseConfig;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Stores the last successful view from each origin server. */
final class CrossStoreOrderViews implements AutoCloseable {
    private final java.util.concurrent.ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "cross-store-order-views");
                thread.setDaemon(true);
                return thread;
            });

    void start() {
        worker.scheduleWithFixedDelay(this::refresh, 2, 15, TimeUnit.SECONDS);
    }

    private void refresh() {
        if (ServerRoleGuard.state() != ServerRoleGuard.State.PRIMARY || !CrossStoreOrderPeer.configured()) return;
        Integer local = DatabaseConfig.load().locationId();
        if (local == null) return;
        try (Connection c = DB.getConnection()) {
            CrossStoreOrderTill.reconcile(c,local);
            CrossStoreOrderStock.reconcile(c,local);
            for (var store : CrossStoreOrders.stores(c, local)) {
                JsonObject reply;
                try {
                    reply = CrossStoreOrderPeer.request(store.locationId(), "LIST", new JsonObject());
                } catch (EmployeeWebServer.WebError offline) {
                    continue;
                }
                c.setAutoCommit(false);
                try {
                    saveRows(c, local, store.locationId(), reply);
                    c.commit();
                } catch (SQLException | RuntimeException invalid) {
                    c.rollback();
                    throw invalid;
                } finally {
                    c.setAutoCommit(true);
                }
            }
        } catch (Exception failed) {
            System.err.println("Could not refresh shared orders (" + failed.getClass().getSimpleName() + ").");
        }
    }

    private static void saveRows(Connection c, int local, int origin, JsonObject reply) throws SQLException {
        List<Long> included = new ArrayList<>();
        try (var p = c.prepareStatement("""
                INSERT INTO cross_store_order_views(origin_store_id,assigned_store_id,order_id,order_number,row_data)
                VALUES(?,?,?,?,?::jsonb)
                ON CONFLICT(origin_store_id,assigned_store_id,order_id)
                DO UPDATE SET order_number=excluded.order_number,row_data=excluded.row_data,synced_at=now()
                """)) {
            for (var item : reply.getAsJsonArray("orders")) {
                JsonObject data = item.getAsJsonObject();
                if (data.get("originStoreId").getAsInt() != origin || data.get("assignedStoreId").getAsInt() != local)
                    throw new SecurityException("Order projection was addressed to another store.");
                p.setInt(1, origin);
                p.setInt(2, local);
                long order = data.get("orderId").getAsLong();
                included.add(order);
                p.setLong(3, order);
                p.setString(4, data.get("orderNumber").getAsString());
                p.setString(5, data.toString());
                p.addBatch();
            }
            p.executeBatch();
        }
        try (var p = c.prepareStatement("""
                DELETE FROM cross_store_order_views
                WHERE origin_store_id=? AND assigned_store_id=? AND NOT (order_id=ANY(?))
                """)) {
            p.setInt(1, origin);
            p.setInt(2, local);
            p.setArray(3, c.createArrayOf("bigint", included.toArray(Long[]::new)));
            p.executeUpdate();
        }
    }

    static List<CrossStoreOrders.Row> rows(Connection c, int local, String number) throws SQLException {
        List<CrossStoreOrders.Row> rows = new ArrayList<>(CrossStoreOrders.rows(c, local, null));
        try (var p = c.prepareStatement("""
                SELECT row_data::text,synced_at<now()-interval '1 minute'
                FROM cross_store_order_views
                WHERE assigned_store_id=? AND (?::text IS NULL OR upper(order_number)=upper(?))
                ORDER BY synced_at DESC
                """)) {
            p.setInt(1, local);
            p.setString(2, number);
            p.setString(3, number);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    var data = JsonParser.parseString(r.getString(1)).getAsJsonObject();
                    data.addProperty("stale", r.getBoolean(2));
                    rows.add(LanJson.create().fromJson(data, CrossStoreOrders.Row.class));
                }
            }
        }
        return number == null ? rows : rows.stream().filter(row -> row.orderNumber().equalsIgnoreCase(number)).toList();
    }

    static JsonObject details(Connection c, int local, int origin, long order) throws Exception {
        if (local == origin) return CrossStoreOrders.snapshot(c, local, order);
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order);
        try {
            var live = CrossStoreOrderPeer.request(origin, "READ", payload);
            if (live.get("originStoreId").getAsInt() != origin || live.get("assignedStoreId").getAsInt() != local)
                throw new SecurityException("The shared order was addressed to another store.");
            try (var p = c.prepareStatement("""
                    UPDATE cross_store_order_views SET snapshot=?::jsonb,snapshot_at=now()
                    WHERE origin_store_id=? AND assigned_store_id=? AND order_id=?
                    """)) {
                p.setString(1, live.toString());
                p.setInt(2, origin);
                p.setInt(3, local);
                p.setLong(4, order);
                p.executeUpdate();
            }
            live.add("localTill",CrossStoreOrderTill.latest(c,local,origin,order));
            return live;
        } catch (EmployeeWebServer.WebError failed) {
            if (failed.status != 503) throw failed;
            try (var p = c.prepareStatement("""
                    SELECT snapshot::text,snapshot_at FROM cross_store_order_views
                    WHERE origin_store_id=? AND assigned_store_id=? AND order_id=? AND snapshot IS NOT NULL
                    """)) {
                p.setInt(1, origin);
                p.setInt(2, local);
                p.setLong(3, order);
                try (var r = p.executeQuery()) {
                    if (!r.next()) throw failed;
                    var saved = JsonParser.parseString(r.getString(1)).getAsJsonObject();
                    Instant timestamp = r.getTimestamp(2).toInstant();
                    saved.addProperty("stale", true);
                    saved.addProperty("snapshotAt", timestamp.toString());
                    saved.add("localTill",CrossStoreOrderTill.latest(c,local,origin,order));
                    return saved;
                }
            }
        }
    }

    static boolean contains(Connection c,int local,int origin,long order)throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT 1 FROM cross_store_order_views WHERE assigned_store_id=? AND origin_store_id=? AND order_id=?
                """)){
            p.setInt(1,local);p.setInt(2,origin);p.setLong(3,order);
            try(var r=p.executeQuery()){return r.next();}
        }
    }

    @Override public void close() {
        worker.shutdownNow();
    }
}
