package services;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class SublimationOrderModels {
    record Design(UUID id, String title) {}
    record Result(Long itemId, Long variantId, LanApiClient.SublimationSetup setup, List<Design> designs) {}

    private SublimationOrderModels() {}

    static boolean linked(Connection connection, int location, long order, long line, UUID project) throws Exception {
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM publication_projects p
                JOIN custom_orders o ON o.custom_order_id = p.order_id AND o.location_id = p.location_id
                JOIN custom_order_lines l ON l.custom_order_id = o.custom_order_id AND l.custom_order_line_id = p.line_id
                WHERE p.location_id = ? AND p.order_id = ? AND p.line_id = ? AND p.project_id = ? AND NOT p.is_template
                FOR SHARE OF p, o, l
                """)) {
            query.setInt(1, location);
            query.setLong(2, order);
            query.setLong(3, line);
            query.setObject(4, project);
            try (var rows = query.executeQuery()) { return rows.next(); }
        }
    }

    static boolean matchesBlank(Connection connection, int location, long order, long line, long item,
                                Long variant) throws Exception {
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM custom_order_lines l JOIN custom_orders o ON o.custom_order_id = l.custom_order_id
                WHERE o.location_id = ? AND o.custom_order_id = ? AND l.custom_order_line_id = ?
                    AND l.custom_item_id = ? AND l.custom_variant_id IS NOT DISTINCT FROM ?::bigint
                FOR SHARE OF o, l
                """)) {
            query.setInt(1, location);
            query.setLong(2, order);
            query.setLong(3, line);
            query.setLong(4, item);
            query.setObject(5, variant);
            try (var rows = query.executeQuery()) { return rows.next(); }
        }
    }

    static Result read(Connection connection, int location, long order, long line) throws Exception {
        Long item;
        Long variant;
        try (var query = connection.prepareStatement("""
                SELECT l.custom_item_id, l.custom_variant_id
                FROM custom_order_lines l JOIN custom_orders o ON o.custom_order_id = l.custom_order_id
                WHERE o.location_id = ? AND o.custom_order_id = ? AND l.custom_order_line_id = ?
                """)) {
            query.setInt(1, location);
            query.setLong(2, order);
            query.setLong(3, line);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return null;
                item = rows.getObject(1, Long.class);
                variant = rows.getObject(2, Long.class);
            }
        }
        if (item == null) return new Result(null, variant, null, List.of());
        var setup = StudioSublimationSetups.current().read(location, item, variant);
        var designs = new ArrayList<Design>();
        try (var query = connection.prepareStatement("""
                SELECT project_id, title FROM publication_projects
                WHERE location_id = ? AND order_id = ? AND line_id = ? AND NOT is_template
                ORDER BY updated_at DESC, project_id LIMIT 30
                """)) {
            query.setInt(1, location);
            query.setLong(2, order);
            query.setLong(3, line);
            try (var rows = query.executeQuery()) {
                while (rows.next()) designs.add(new Design(rows.getObject(1, UUID.class), rows.getString(2)));
            }
        }
        return new Result(item, variant, setup, designs);
    }
}
