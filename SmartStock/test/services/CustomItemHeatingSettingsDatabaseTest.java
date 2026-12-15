package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CustomItemHeatingSettingsDatabaseTest {
    @Test void heatingSettingsRoundTripAcrossCatalogSaves() throws Exception {
        String admin = System.getProperty("custom.stock.test.admin", "");
        assumeTrue(!admin.isEmpty());
        assertEquals("jdbc:postgresql://127.0.0.1:55439/postgres", admin);
        String database = "custom_heat_" + UUID.randomUUID().toString().replace("-", "");
        try (var root = DriverManager.getConnection(admin, "custom_stock_test", "");
             var statement = root.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
            try (var c = DriverManager.getConnection(admin.replace("/postgres", "/" + database), "custom_stock_test", "")) {
                SchemaContractService.installLocalBaseline(c);
                assertTrue(SchemaContractService.validateLocal(c).ready());
                try (var local = c.createStatement()) {
                    local.execute("ALTER TABLE custom_order_items DROP COLUMN heating_settings");
                    local.execute("INSERT INTO locations (location_id,name) VALUES (910,'Heating test store')");
                }
                try (var metadata = c.prepareStatement("""
                        UPDATE smartstock_schema_metadata SET catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL'
                        """)) {
                    metadata.setString(1, SchemaContractService.catalogFingerprint(c, List.of("public")));
                    metadata.executeUpdate();
                }
                SchemaContractService.requireLocalReady(c);
                SchemaContractService.ensureCustomItemHeatingSettingsUpgrade(c);
                assertTrue(SchemaContractService.validateLocal(c).ready());

                JsonObject item = JsonParser.parseString("""
                        {"name":"Test sublimation mug","itemType":"Mug","brand":"Test brand",
                         "active":true,"isSublimation":true,
                         "heatingSettings":{"timeSeconds":45,"pressure":"KG","pressureKg":2.5,
                                            "temperature":195,"temperatureUnit":"C"}}
                        """).getAsJsonObject();
                c.setAutoCommit(false);
                long id = save(c, item);
                c.commit();
                var kg = new HeatingSettings(45, HeatingSettings.Pressure.KG, new BigDecimal("2.5"),
                        new BigDecimal("195"), HeatingSettings.TemperatureUnit.C);
                assertEquals(kg, load(c, id));

                try (var legacy = c.prepareStatement(
                        "UPDATE custom_order_items SET heating_settings=?::jsonb WHERE custom_item_id=?")) {
                    legacy.setString(1, LanJson.create().toJson(kg));
                    legacy.setLong(2, id);
                    legacy.executeUpdate();
                }
                assertArrayEquals(new HeatingSettings[]{kg}, loadPresets(c, id));

                item.addProperty("itemId", id);
                item.remove("isSublimation");
                item.remove("heatingSettings");
                save(c, item);
                assertEquals(kg, load(c, id));

                item.add("heatingSettings", JsonParser.parseString("""
                        {"timeSeconds":30,"pressure":"MEDIUM","temperature":360,"temperatureUnit":"F"}
                        """));
                save(c, item);
                c.commit();
                var medium = new HeatingSettings(30, HeatingSettings.Pressure.MEDIUM, null,
                        new BigDecimal("360"), HeatingSettings.TemperatureUnit.F);
                assertEquals(medium, load(c, id));

                item.getAsJsonObject("heatingSettings").addProperty("pressure", "KG");
                assertThrows(IllegalArgumentException.class, () -> save(c, item));
                c.rollback();
                assertEquals(medium, load(c, id));

                item.remove("heatingSettings");
                var first = new HeatingSettings(45, HeatingSettings.Pressure.KG, new BigDecimal("2.5"),
                        new BigDecimal("195"), HeatingSettings.TemperatureUnit.C,
                        HeatingSettings.Machine.HEAT_PRESS_3D, HeatingSettings.Wrap.VACUUM);
                var second = new HeatingSettings(55, HeatingSettings.Pressure.HIGH, null, new BigDecimal("380"),
                        HeatingSettings.TemperatureUnit.F, HeatingSettings.Machine.AUTOMATIC_HEAT_PRESS,
                        HeatingSettings.Wrap.MUG_CLAMP);
                var third = new HeatingSettings(60, HeatingSettings.Pressure.MEDIUM, null, new BigDecimal("200"),
                        HeatingSettings.TemperatureUnit.C, HeatingSettings.Machine.MANUAL_HEAT_PRESS,
                        HeatingSettings.Wrap.MUG_CLAMP);
                var fourth = new HeatingSettings(90, HeatingSettings.Pressure.LOW, null, new BigDecimal("350"),
                        HeatingSettings.TemperatureUnit.F, HeatingSettings.Machine.OVEN, HeatingSettings.Wrap.SHRINK_WRAP);
                var all = new HeatingSettings[]{first, second, third, fourth};
                var codec = LanJson.create();
                var requested = codec.toJsonTree(all).getAsJsonArray();
                item.add("heatingPresets", requested);
                save(c, item);
                c.commit();
                assertArrayEquals(all, loadPresets(c, id));

                requested.add(codec.toJsonTree(fourth));
                assertThrows(IllegalArgumentException.class, () -> save(c, item));
                c.rollback();
                assertArrayEquals(all, loadPresets(c, id));

                item.remove("heatingPresets");
                item.addProperty("isSublimation", true);
                item.addProperty("description", "Edited in the inventory grid");
                save(c, item);
                assertArrayEquals(all, loadPresets(c, id));

                item.add("heatingSettings", codec.toJsonTree(medium));
                save(c, item);
                var updatedFirst = new HeatingSettings(30, HeatingSettings.Pressure.MEDIUM, null, new BigDecimal("360"),
                        HeatingSettings.TemperatureUnit.F, first.machine(), first.wrap());
                assertArrayEquals(new HeatingSettings[]{updatedFirst, second, third, fourth}, loadPresets(c, id));

                item.add("heatingSettings", new JsonObject());
                save(c, item);
                assertArrayEquals(new HeatingSettings[]{null, second, third, fourth}, loadPresets(c, id));

                item.remove("heatingSettings");
                item.add("heatingPresets", new JsonArray());
                save(c, item);
                assertArrayEquals(new HeatingSettings[0], loadPresets(c, id));
                assertNull(load(c, id));
                c.commit();

                item.addProperty("isSublimation", false);
                item.add("heatingPresets", codec.toJsonTree(all));
                assertThrows(IllegalArgumentException.class, () -> save(c, item));
                c.rollback();
            } finally {
                statement.execute("DROP DATABASE " + database);
            }
        }
    }

    private static long save(Connection c, JsonObject item) throws Exception {
        JsonObject request = new JsonObject();
        request.add("item", item);
        return LanCustomOrderCatalogAdminService.mutate(c, "SAVE_ITEM", request, 910);
    }

    private static HeatingSettings load(Connection c, long id) throws Exception {
        return loadItem(c, id).heatingSettings();
    }

    private static HeatingSettings[] loadPresets(Connection c, long id) throws Exception {
        return loadItem(c, id).heatingPresets();
    }

    private static LanCustomOrderCatalogAdminService.Item loadItem(Connection c, long id) throws Exception {
        return LanCustomOrderCatalogAdminService.load(c, 910).items().stream()
                .filter(item -> item.itemId() == id).findFirst().orElseThrow();
    }
}
