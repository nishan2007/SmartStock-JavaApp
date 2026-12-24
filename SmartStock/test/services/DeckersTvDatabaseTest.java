package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import services.LanApiClient.TvSettings;

import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="smartstock.tv.test.jdbc",matches="jdbc:postgresql://127\\.0\\.0\\.1:56574/deckers_tv_test")
class DeckersTvDatabaseTest {
    @Test void savesIndependentScreensAndRechecksStockPriceAndRevision() throws Exception {
        String url = System.getProperty("smartstock.tv.test.jdbc");
        UUID till = UUID.randomUUID(), mini = UUID.randomUUID();
        var look = new DeckersTvStyle(DeckersTvStyle.Design.CITRUS, DeckersTvStyle.Transition.IRIS,
                DeckersTvStyle.Pace.GENTLE, true, true, "Find it in store");
        try (var c = DriverManager.getConnection(url, "tv_test", ""); var s = c.createStatement()) {
            SchemaContractService.installLocalBaseline(c);
            SqlScriptRunner.runResource(c, "database/migrations/v1_after/20261223120000_deckers_tv.sql");
            SqlScriptRunner.runResource(c, "database/migrations/v1_after/20261223130000_deckers_tv_playlists.sql");
            SqlScriptRunner.runResource(c, "database/migrations/v1_after/20261223150000_deckers_tv_presentation.sql");
            s.execute("""
                    INSERT INTO locations(location_id,name,receipt_store_code) VALUES (901,'TV Test','0901');
                    INSERT INTO devices(device_id,installation_id,device_name,is_approved,last_store_id)
                    VALUES ('%s','a','Till',true,901), ('%s','b','Mini',true,901);
                    INSERT INTO products(product_id,name,sku,price) VALUES (901,'Pen','TV1',100),(902,'Book','TV2',200);
                    INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES (901,901,5),(902,901,2);
                    """.formatted(till, mini));
            DeckersTvStore.announce(c, 901, till, "HDMI");
            DeckersTvStore.announce(c, 901, mini, "Dedicated TV");
            var screens = DeckersTvStore.screens(c, 901);
            assertEquals(2, screens.size());
            assertTrue(DeckersTvStore.screens(c, 902).isEmpty());
            assertTrue(DeckersTvStore.playback(c, 901, till, "HDMI").ads().isEmpty());
            var first = new TvSettings(screens.get(1).id(), "Checkout", List.of(902,901), 12, true, 0);
            var second = new TvSettings(screens.get(0).id(), "Entrance", List.of(901), 8, true, 0);
            assertFalse(DeckersTvStore.configure(c, 902, first));
            assertTrue(DeckersTvStore.configure(c, 901, first));
            assertFalse(DeckersTvStore.configure(c, 901, first));
            assertTrue(DeckersTvStore.configure(c, 901, second));
            DeckersTvStore.announce(c, 901, till, LanApiClient.TV_MAIN);
            var primary = DeckersTvStore.screens(c, 901, till).stream()
                    .filter(LanApiClient.TvScreen::main).findFirst().orElseThrow();
            assertTrue(primary.local());
            assertFalse(primary.enabled());
            assertEquals(DeckersTvStyle.DEFAULT, primary.style());
            assertTrue(DeckersTvStore.playback(c, 901, till, LanApiClient.TV_MAIN).ads().isEmpty());
            assertFalse(DeckersTvStore.configure(c, 901,
                    new TvSettings(primary.id(), "Main", List.of(901), 7, true, 0)));
            assertTrue(DeckersTvStore.configure(c, 901,
                    new TvSettings(primary.id(), "Main", List.of(901), 7, true, 0, true)));
            DeckersTvStore.announce(c, 901, mini, "DISPLAY2");
            DeckersTvStore.announce(c, 901, mini, "DISPLAY3");
            for (var screen : DeckersTvStore.screens(c, 901)) {
                if (!screen.output().startsWith("DISPLAY")) continue;
                boolean left = screen.output().equals("DISPLAY2");
                assertTrue(DeckersTvStore.configure(c, 901, new TvSettings(screen.id(),
                        left ? "Left" : "Right", List.of(left ? 901 : 902), left ? 5 : 9, true, 0,
                        false, null, 0, left ? look : null)));
            }
        }
        try (var c = DriverManager.getConnection(url, "tv_test", ""); var s = c.createStatement()) {
            DeckersTvStore.announce(c, 901, till, "HDMI");
            var playback = DeckersTvStore.playback(c, 901, till, "HDMI");
            assertEquals(List.of(902,901), playback.ads().stream().map(LanApiClient.TvAd::productId).toList());
            assertEquals(12, playback.seconds());
            var primary = DeckersTvStore.screens(c, 901, mini).stream()
                    .filter(LanApiClient.TvScreen::main).findFirst().orElseThrow();
            assertFalse(primary.local());
            assertTrue(primary.enabled());
            var mainAds = DeckersTvStore.playback(c, 901, till, LanApiClient.TV_MAIN);
            assertEquals(1, mainAds.ads().size());
            assertEquals(primary.revision(), mainAds.revision());
            assertTrue(DeckersTvStore.configure(c, 901,
                    new TvSettings(primary.id(), "Main", primary.ids(), 7, false, primary.revision())));
            assertTrue(DeckersTvStore.playback(c, 901, till, LanApiClient.TV_MAIN).ads().isEmpty());
            assertEquals(playback, DeckersTvStore.playback(c, 901, till, "HDMI"));
            assertTrue(DeckersTvStore.playback(c, 901, mini, "HDMI").ads().isEmpty());
            assertEquals(8, DeckersTvStore.playback(c, 901, mini, "Dedicated TV").seconds());
            var left = DeckersTvStore.playback(c, 901, mini, "DISPLAY2");
            var right = DeckersTvStore.playback(c, 901, mini, "DISPLAY3");
            assertEquals(look, left.style());
            assertEquals(DeckersTvStyle.DEFAULT, right.style());
            assertTrue(left.enabled());
            var live = new DeckersTvLive();
            live.report(901, mini, "DISPLAY3", new LanApiClient.TvReport(LanApiClient.TvState.PLAYING,
                    right.revision(), right.ads().get(0), false), right);
            var remote = DeckersTvStore.screens(c, 901, till, live);
            assertEquals(1, remote.stream().filter(row -> row.now() != null).count());
            assertEquals(right.ads().get(0), remote.stream().filter(row -> row.output().equals("DISPLAY3"))
                    .findFirst().orElseThrow().now().ad());
            assertEquals(901, left.ads().get(0).productId());
            assertEquals(902, right.ads().get(0).productId());
            assertEquals(5, left.seconds());
            assertEquals(9, right.seconds());
            var screen = DeckersTvStore.screens(c, 901).stream()
                    .filter(row -> row.output().equals("DISPLAY2")).findFirst().orElseThrow();
            assertTrue(DeckersTvStore.configure(c, 901, new TvSettings(screen.id(), screen.label(),
                    screen.ids(), screen.seconds(), false, screen.revision())));
            assertTrue(DeckersTvStore.playback(c, 901, mini, "DISPLAY2").ads().isEmpty());
            assertEquals(right, DeckersTvStore.playback(c, 901, mini, "DISPLAY3"));
            s.execute("UPDATE inventory SET quantity_on_hand=0 WHERE product_id=902; UPDATE products SET price=150 WHERE product_id=901");
            var changed = DeckersTvStore.playback(c, 901, till, "HDMI");
            assertEquals(1, changed.ads().size());
            assertEquals(150, changed.ads().get(0).price().intValueExact());
            var saved = DeckersTvStore.screens(c, 901).stream()
                    .filter(row -> row.output().equals("HDMI")).findFirst().orElseThrow();
            assertEquals("Checkout", saved.label());
            assertEquals(List.of(902,901), saved.ids());
            assertTrue(DeckersTvStore.configure(c, 901, new TvSettings(saved.id(), saved.label(), saved.ids(),
                    saved.seconds(), false, saved.revision())));
            assertTrue(DeckersTvStore.playback(c, 901, till, "HDMI").ads().isEmpty());
            assertEquals(1, DeckersTvStore.playback(c, 901, mini, "Dedicated TV").ads().size());
            s.execute("UPDATE inventory SET quantity_on_hand=3 WHERE product_id=902");
            var shared = DeckersTvStore.savePlaylist(c, 901,
                    new LanApiClient.TvPlaylist(null, "Back to school", List.of(902,901), 0));
            var other = DeckersTvStore.savePlaylist(c, 901,
                    new LanApiClient.TvPlaylist(null, "Pens", List.of(901), 0));
            assertEquals(List.of(shared, other), DeckersTvStore.playlists(c, 901));
            assertTrue(DeckersTvStore.playlists(c, 902).isEmpty());
            assertNull(DeckersTvStore.savePlaylist(c, 902, shared));
            var screens = DeckersTvStore.screens(c, 901);
            var batch = screens.stream().filter(t -> t.output().startsWith("DISPLAY")).map(t ->
                    new TvSettings(t.id(), t.label(), List.of(), t.seconds(), true, t.revision(), false,
                            shared.id(), shared.revision())).toArray(TvSettings[]::new);
            assertEquals(2, batch.length);
            assertTrue(DeckersTvStore.assign(c, 901, batch));
            assertFalse(DeckersTvStore.removePlaylist(c, 901, shared.id(), shared.revision()));
            assertFalse(DeckersTvStore.removePlaylist(c, 902, other.id(), other.revision()));
            var linked = DeckersTvStore.screens(c, 901).stream().filter(t -> t.output().startsWith("DISPLAY"))
                    .sorted(java.util.Comparator.comparing(LanApiClient.TvScreen::id)).toList();
            var a = linked.get(0);
            var b = linked.get(1);
            assertFalse(DeckersTvStore.assign(c, 901, new TvSettings[]{
                    new TvSettings(a.id(), a.label(), List.of(), 9, true, a.revision(), false, other.id(), other.revision()),
                    new TvSettings(b.id(), b.label(), List.of(), 9, true, b.revision()-1, false, other.id(), other.revision())
            }));
            assertEquals(2, DeckersTvStore.screens(c, 901).stream()
                    .filter(t -> shared.id().equals(t.playlistId())).count());
            var mainTarget = DeckersTvStore.screens(c, 901).stream().filter(LanApiClient.TvScreen::main)
                    .findFirst().orElseThrow();
            assertFalse(DeckersTvStore.assign(c, 901, new TvSettings[]{
                    new TvSettings(mainTarget.id(), "Main", List.of(), 9, true, mainTarget.revision(),
                            false, shared.id(), shared.revision())
            }));
            for (String output : List.of("DISPLAY2","DISPLAY3")) {
                var playing = DeckersTvStore.playback(c, 901, mini, output);
                assertEquals(List.of(902,901), playing.ads().stream().map(LanApiClient.TvAd::productId).toList());
                assertEquals(output.endsWith("2") ? 5 : 9, playing.seconds());
                assertEquals(output.endsWith("2") ? look : DeckersTvStyle.DEFAULT, playing.style());
            }
            var revised = DeckersTvStore.savePlaylist(c, 901,
                    new LanApiClient.TvPlaylist(shared.id(), shared.name(), List.of(902), shared.revision()));
            assertNull(DeckersTvStore.savePlaylist(c, 901, shared));
            assertFalse(DeckersTvStore.assign(c, 901, batch));
            for (String output : List.of("DISPLAY2","DISPLAY3")) {
                var playing = DeckersTvStore.playback(c, 901, mini, output);
                assertEquals(revised.ids(), playing.ads().stream().map(LanApiClient.TvAd::productId).toList());
            }
            var display = DeckersTvStore.screens(c, 901).stream()
                    .filter(t -> t.output().equals("DISPLAY2")).findFirst().orElseThrow();
            assertEquals(shared.id(), display.playlistId());
            assertEquals(look, display.style());
            assertFalse(DeckersTvStore.removePlaylist(c, 901, other.id(), other.revision() + 1));
            assertTrue(DeckersTvStore.removePlaylist(c, 901, other.id(), other.revision()));
            assertTrue(DeckersTvStore.configure(c, 901, new TvSettings(display.id(), display.label(), List.of(),
                    8, true, display.revision(), false, LanApiClient.TV_CATALOG, 0)));
            UUID landscape = UUID.randomUUID(), portrait = UUID.randomUUID();
            s.execute("""
                    INSERT INTO image_assets(asset_id,category,bucket_name,object_path) VALUES
                        ('%1$s','PRODUCT','test','wide'),('%2$s','PRODUCT','test','tall');
                    UPDATE products SET image_url='smartstock-asset:%1$s',
                        additional_image_urls='["smartstock-asset:%2$s"]' WHERE product_id=901;
                    INSERT INTO product_image_coverage(product_id,image_kind,image_reference,pixel_width,pixel_height)
                    VALUES (901,'ad_landscape','smartstock-asset:%1$s',1920,1080),
                           (901,'ad_story','smartstock-asset:%2$s',1080,1920);
                    """.formatted(landscape,portrait));
            var wide = DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_landscape");
            assertEquals(1, wide.ads().size());
            assertEquals(wide.ads(), DeckersTvStore.catalogPreview(c, 901, "ad_landscape"));
            assertTrue(DeckersTvStore.catalogPreview(c, 902, "ad_landscape").isEmpty());
            assertTrue(DeckersTvStore.assignedImage(c, 901, mini, "DISPLAY2", "ad_landscape", "smartstock-asset:" + landscape));
            assertFalse(DeckersTvStore.assignedImage(c, 901, till, "DISPLAY2", "ad_landscape", "smartstock-asset:" + landscape));
            assertFalse(DeckersTvStore.assignedImage(c, 901, mini, "DISPLAY2", "ad_landscape", "smartstock-asset:" + portrait));
            assertEquals("smartstock-asset:" + landscape, wide.ads().get(0).imageUrl());
            assertEquals("ad_landscape", wide.ads().get(0).artwork());
            assertEquals("smartstock-asset:" + portrait,
                    DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_story").ads().get(0).imageUrl());
            assertTrue(DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_square").ads().isEmpty());
            s.execute("UPDATE inventory SET quantity_on_hand=0 WHERE product_id=901");
            var standby = DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_landscape");
            assertTrue(standby.ads().isEmpty());
            assertTrue(standby.enabled());
            assertEquals(look, standby.style());
            assertEquals(wide.revision(), standby.revision());
            assertNotEquals(wide.contentTag(), standby.contentTag());
            assertTrue(DeckersTvStore.catalogPreview(c, 901, "ad_landscape").isEmpty());
            assertFalse(DeckersTvStore.assignedImage(c, 901, mini, "DISPLAY2", "ad_landscape", "smartstock-asset:" + landscape));
            s.execute("UPDATE inventory SET quantity_on_hand=2 WHERE product_id=901");
            assertEquals(wide, DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_landscape"));
            s.execute("UPDATE products SET image_url=NULL WHERE product_id=901");
            assertTrue(DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_landscape").ads().isEmpty());

            // The catalogue has no manual-list cap. Test exclusions on either side of that boundary.
            s.execute("""
                    CREATE TEMP TABLE tv_fixture AS SELECT id,gen_random_uuid() asset FROM generate_series(1001,1250) id;
                    INSERT INTO image_assets(asset_id,category,bucket_name,object_path,access_level,lifecycle_status)
                        SELECT asset,'PRODUCT','test','art/'||id,
                            CASE WHEN id=1001 THEN 'AUTHENTICATED' ELSE 'PUBLIC' END,
                            CASE WHEN id=1002 THEN 'DELETE_PENDING' ELSE 'ACTIVE' END FROM tv_fixture;
                    INSERT INTO products(product_id,name,sku,price,image_url,is_active)
                        SELECT id,'Book '||id,'TV'||id,42,'smartstock-asset:'||asset,id<>1201 FROM tv_fixture;
                    INSERT INTO inventory(product_id,location_id,quantity_on_hand)
                        SELECT id,901,CASE WHEN id=1234 THEN 0 ELSE 3 END FROM tv_fixture;
                    INSERT INTO product_image_coverage(product_id,image_kind,image_reference,pixel_width,pixel_height)
                        SELECT id,'ad_square','smartstock-asset:'||asset,1080,1080 FROM tv_fixture WHERE id<>1200;
                    """);
            var catalog = DeckersTvStore.playback(c, 901, mini, "DISPLAY2", "ad_square");
            assertEquals(245, catalog.ads().size());
            assertEquals(DeckersTvStore.catalogPreview(c, 901, "ad_square"), catalog.ads());
            assertEquals(1003, catalog.ads().get(0).productId());
            assertEquals(1250, catalog.ads().get(244).productId());
            assertFalse(catalog.ads().stream().anyMatch(ad -> List.of(1200,1201,1234).contains(ad.productId())));
            assertThrows(IllegalArgumentException.class, () -> DeckersTvStore.savePlaylist(c, 901,
                    new LanApiClient.TvPlaylist(null, "Manual", catalog.ads().stream().map(LanApiClient.TvAd::productId).toList(), 0)));
        }
    }
}
