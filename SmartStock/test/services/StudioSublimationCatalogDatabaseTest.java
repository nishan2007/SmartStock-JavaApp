package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "smartstock.test.inventoryJdbc", matches = "jdbc:postgresql://127\\.0\\.0\\.1:55451/postgres")
class StudioSublimationCatalogDatabaseTest {
    @Test void savedOrderModelsAreScopedToTheSelectedStoreOrderAndLine() throws Exception {
        try (var connection = DriverManager.getConnection(System.getProperty("smartstock.test.inventoryJdbc"), "inventory_test", "");
             var sql = connection.createStatement()) {
            sql.execute("CREATE TEMP TABLE custom_orders(custom_order_id bigint, location_id int)");
            sql.execute("""
                    CREATE TEMP TABLE custom_order_lines(custom_order_line_id bigint, custom_order_id bigint,
                        custom_item_id bigint, custom_variant_id bigint)
                    """);
            sql.execute("""
                    CREATE TEMP TABLE publication_projects(project_id uuid, title text, location_id int, order_id bigint,
                        line_id bigint, is_template boolean, updated_at timestamptz)
                    """);
            sql.execute("INSERT INTO custom_orders VALUES (10, 1), (20, 2)");
            sql.execute("INSERT INTO custom_order_lines VALUES (11, 10, 100001, 200001), (12, 10, 100001, 200002), (21, 20, 100001, 200001)");
            var project = java.util.UUID.randomUUID();
            try (var insert = connection.prepareStatement(
                    "INSERT INTO publication_projects VALUES (?, 'linked studio design', 1, 10, 11, false, now())")) {
                insert.setObject(1, project);
                insert.executeUpdate();
            }
            var selected = SublimationOrderModels.read(connection, 1, 10, 11);
            assertEquals(200001L, selected.variantId());
            assertEquals(project, selected.designs().get(0).id());
            assertTrue(SublimationOrderModels.linked(connection, 1, 10, 11, project));
            assertTrue(SublimationOrderModels.matchesBlank(connection, 1, 10, 11, 100001, 200001L));
            assertFalse(SublimationOrderModels.matchesBlank(connection, 1, 10, 11, 100001, 200002L));
            assertFalse(SublimationOrderModels.linked(connection, 1, 10, 12, project));
            assertFalse(SublimationOrderModels.linked(connection, 2, 10, 11, project));
            assertNull(SublimationOrderModels.read(connection, 2, 10, 11));
            assertTrue(SublimationOrderModels.read(connection, 1, 10, 12).designs().isEmpty());
        }
    }

    @Test void liveCatalogUsesTheVariantMeasurementAsAWholeAndNeverGuessesDimensions() throws Exception {
        try (var connection = DriverManager.getConnection(System.getProperty("smartstock.test.inventoryJdbc"), "inventory_test", "");
             var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TEMP TABLE custom_order_items(custom_item_id bigint, item_name text, color text,
                      template_width numeric, template_height numeric, template_unit text, template_uses_order_area boolean,
                      has_variants boolean, is_sublimation boolean, is_active boolean, is_archived boolean, product_type text)
                    """);
            sql.execute("""
                    CREATE TEMP TABLE custom_order_item_variants(custom_variant_id bigint, custom_item_id bigint, variant_name text,
                      color text, template_width numeric, template_height numeric, template_unit text,
                      template_uses_order_area boolean, is_active boolean)
                    """);
            sql.execute("""
                    INSERT INTO custom_order_items VALUES
                      (3,'Two tone glass water bottles',NULL,20,8,'CM',false,true,true,true,false,'INVENTORY'),
                      (4,'Two-tone glass water bottle',NULL,7,3,'IN',false,false,true,true,false,'INVENTORY'),
                      (5,'Other water bottle',NULL,7,3,'IN',false,false,true,true,false,'INVENTORY'),
                      (6,'Two tone glass water bottles',NULL,7,3,'IN',false,false,true,true,true,'INVENTORY')
                    """);
            sql.execute("""
                    INSERT INTO custom_order_item_variants VALUES
                      (10,3,'Blue','Blue',7,4,'IN',NULL,true),
                      (11,3,'Green','Green',NULL,NULL,NULL,NULL,true),
                      (12,3,'Red','Red',NULL,4,'IN',NULL,true),
                      (13,3,'Yellow','Yellow',7,4,'IN',true,true),
                      (14,3,'Inactive','Grey',7,4,'IN',NULL,false)
                    """);
            sql.execute("ALTER TABLE custom_order_items ADD COLUMN heating_settings jsonb");
            sql.execute("ALTER TABLE custom_order_items ADD COLUMN size text");
            sql.execute("ALTER TABLE custom_order_item_variants ADD COLUMN size text");
            sql.execute("UPDATE custom_order_items SET size = ' 11oz ' WHERE custom_item_id = 3");
            sql.execute("UPDATE custom_order_item_variants SET size = ' 20oz ' WHERE custom_variant_id = 10");
            sql.execute("UPDATE custom_order_item_variants SET size = ' ' WHERE custom_variant_id = 11");
            sql.execute("""
                    UPDATE custom_order_items SET heating_settings =
                       '{"presets":[null,{"timeSeconds":45,"pressure":"KG","pressureKg":2.5,"temperature":195,
                         "temperatureUnit":"C","machine":"HEAT_PRESS_3D","wrap":"VACUUM"}]}'::jsonb
                    WHERE custom_item_id = 3
                    """);
            var templates = StudioSublimationCatalog.list(connection);
            assertEquals(6, templates.size());
            assertEquals(new BigDecimal("7"), templates.stream().filter(t -> t.itemId() == 5).findFirst().orElseThrow().width());
            var variants = templates.stream().filter(t -> t.variantId() != null)
                    .collect(Collectors.toMap(LanApiClient.SublimationTemplate::variantId, Function.identity()));
            assertEquals(new BigDecimal("7"), variants.get(10L).width());
            assertEquals("IN", variants.get(10L).unit());
            assertEquals("20oz", variants.get(10L).productSize());
            assertEquals(new BigDecimal("20"), variants.get(11L).width());
            assertEquals("CM", variants.get(11L).unit());
            assertEquals("11oz", variants.get(11L).productSize());
            var heat = variants.get(10L).heatingPresets();
            assertEquals(2, heat.length);
            assertNull(heat[0]);
            assertEquals(HeatingSettings.Machine.HEAT_PRESS_3D, heat[1].machine());
            assertEquals(new BigDecimal("195"), heat[1].temperature());
            assertArrayEquals(heat, variants.get(11L).heatingPresets());
            assertNull(variants.get(12L).width());
            assertNull(variants.get(13L).width());
            assertFalse(variants.containsKey(14L));
            sql.execute("ALTER TABLE custom_order_items ADD COLUMN is_shirt boolean DEFAULT false, ADD COLUMN updated_at timestamptz");
            connection.setAutoCommit(false);
            var size = new com.google.gson.JsonObject();
            size.addProperty("templateWidth", new BigDecimal("9.75"));
            size.addProperty("templateHeight", new BigDecimal("8.25"));
            size.addProperty("templateUnit", "IN");
            StudioSublimationCatalog.saveSize(connection, variants.get(11L), size);
            assertThrows(IllegalArgumentException.class, () -> StudioSublimationCatalog.saveSize(connection, variants.get(11L), size));
            assertThrows(IllegalArgumentException.class, () -> StudioSublimationCatalog.saveSize(connection, variants.get(13L), size));
            var plain = templates.stream().filter(t -> t.itemId() == 4).findFirst().orElseThrow();
            StudioSublimationCatalog.saveSize(connection, plain, size);
            var updated = StudioSublimationCatalog.list(connection);
            assertEquals(2, updated.stream().filter(t -> new BigDecimal("9.75").equals(t.width())).count());
            assertEquals(new BigDecimal("7"), updated.stream().filter(t -> Long.valueOf(10).equals(t.variantId())).findFirst().orElseThrow().width());
            connection.rollback();
        }
    }
}
