package services;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Finished print areas for the sublimation products supported by Smart Studio. */
final class StudioSublimationCatalog {
    static final String PATH = "/v1/studio/sublimation-catalog";
    static final String SETUP_PATH = "/v1/studio/sublimation-setup";

    private StudioSublimationCatalog() {}

    static boolean measured(LanApiClient.SublimationTemplate template) {
        return template.width() != null && template.width().signum() > 0
                && template.height() != null && template.height().signum() > 0
                && template.unit() != null && java.util.Set.of("MM", "CM", "M", "IN", "FT", "YD")
                .contains(template.unit().strip().toUpperCase(java.util.Locale.ROOT));
    }

    static boolean matchesMeasuredArea(LanApiClient.SublimationTemplate template, LanApiClient.SublimationSetup setup) {
        if (!measured(template) || setup.surfaces() == null) return false;
        double millimetres = switch (template.unit().strip().toUpperCase(java.util.Locale.ROOT)) {
            case "IN" -> 25.4;
            case "FT" -> 304.8;
            case "YD" -> 914.4;
            case "CM" -> 10;
            case "M" -> 1000;
            default -> 1;
        };
        double width = template.width().doubleValue() * millimetres;
        double height = template.height().doubleValue() * millimetres;
        return setup.surfaces().stream().anyMatch(surface -> surface != null
                && Math.abs(width - surface.widthMm()) < .001 && Math.abs(height - surface.heightMm()) < .001);
    }

    static LanApiClient.SublimationSetup forCatalog(LanApiClient.SublimationTemplate template, LanApiClient.SublimationSetup setup) {
        if (setup.model() == null || !setup.model().verified() || matchesMeasuredArea(template, setup)) return setup;
        return new LanApiClient.SublimationSetup(setup.revision(), setup.surfaces(), setup.photos(), setup.model().draft());
    }

    static List<LanApiClient.SublimationTemplate> list(Connection connection) throws SQLException {
        // Treat width, height and unit as one measurement. A partial variant value
        // must never mix with the parent dimensions or override their units.
        String sql = """
            SELECT item_id, variant_id, product, variant, color, product_size, heating_settings,
                   CASE WHEN use_parent THEN item_width ELSE variant_width END AS width,
                   CASE WHEN use_parent THEN item_height ELSE variant_height END AS height,
                   CASE WHEN use_parent THEN item_unit ELSE variant_unit END AS unit
            FROM (
                SELECT i.custom_item_id AS item_id, v.custom_variant_id AS variant_id,
                       i.item_name AS product, v.variant_name AS variant, COALESCE(NULLIF(v.color, ''), i.color) AS color,
                       COALESCE(NULLIF(BTRIM(v.size), ''), NULLIF(BTRIM(i.size), '')) AS product_size,
                       i.heating_settings::text AS heating_settings,
                       CASE WHEN NOT i.template_uses_order_area THEN i.template_width END AS item_width,
                       CASE WHEN NOT i.template_uses_order_area THEN i.template_height END AS item_height,
                       i.template_unit AS item_unit,
                       CASE WHEN NOT COALESCE(v.template_uses_order_area, i.template_uses_order_area)
                            THEN v.template_width END AS variant_width,
                       CASE WHEN NOT COALESCE(v.template_uses_order_area, i.template_uses_order_area)
                            THEN v.template_height END AS variant_height,
                       v.template_unit AS variant_unit,
                       NOT COALESCE(v.template_uses_order_area, i.template_uses_order_area)
                           AND v.template_width IS NULL AND v.template_height IS NULL AND v.template_unit IS NULL AS use_parent
                FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v ON v.custom_item_id = i.custom_item_id AND v.is_active
                WHERE i.is_sublimation AND i.is_active AND NOT i.is_archived AND i.product_type = 'INVENTORY'
                    AND (v.custom_variant_id IS NOT NULL OR NOT i.has_variants)
            ) areas
            ORDER BY product, item_id, color, variant, variant_id
            """;
        var templates = new ArrayList<LanApiClient.SublimationTemplate>();
        try (var query = connection.prepareStatement(sql); var rows = query.executeQuery()) {
            while (rows.next()) {
                templates.add(new LanApiClient.SublimationTemplate(rows.getLong("item_id"),
                        rows.getObject("variant_id", Long.class), rows.getString("product"),
                        rows.getString("variant"), rows.getString("color"), rows.getBigDecimal("width"),
                        rows.getBigDecimal("height"), rows.getString("unit"),
                        LanCustomOrderCatalogAdminService.readHeatingPresets(rows.getString("heating_settings")),
                        rows.getString("product_size")));
            }
        }
        return List.copyOf(templates);
    }
}
