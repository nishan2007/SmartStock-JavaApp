package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpsServer;
import data.DatabaseConfig;
import data.DatabaseMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import services.LanApiClient.*;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Real loopback TLS, synthetic identities, disposable PostgreSQL, isolated preferences and credentials. */
@EnabledIfSystemProperty(named="smartstock.tv.https.jdbc", matches="jdbc:postgresql://127\\.0\\.0\\.1:56574/deckers_tv_https_test")
class DeckersTvHttpsTest {
    private static final String URL = "jdbc:postgresql://127.0.0.1:56574/deckers_tv_https_test";
    private static final com.google.gson.Gson JSON = LanJson.create();
    private final String till = UUID.randomUUID().toString();
    private final String mini = UUID.randomUUID().toString();
    private final String manager = UUID.randomUUID().toString();
    private final String viewer = UUID.randomUUID().toString();
    private HttpClient client;
    private URI base;

    @Test void checkoutAndPlayerUseSeparateAuthenticatedConnections(@TempDir Path temp) throws Exception {
        Path home = Files.createDirectory(temp.resolve("deckers-tv-test"));
        String executable = Files.exists(Path.of(System.getProperty("java.home"), "bin", "java.exe")) ? "java.exe" : "java";
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-Xmx260m", "-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC", "-Duser.home=" + home,
                "-Djava.awt.headless=true", "-Dsmartstock.environment=development", "-Dsmartstock.tv.https.jdbc=" + URL,
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                DeckersTvHttpsTest.class.getName());
        child.environment().keySet().removeIf(k -> k.startsWith("SMARTSTOCK_") || k.startsWith("SUPABASE_")
                || Set.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(k));
        var process = child.inheritIO().start();
        try {
            assertTrue(process.waitFor(100, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static void main(String[] args) throws Exception {
        Path home = Path.of(System.getProperty("user.home"));
        assertEquals("deckers-tv-test", home.getFileName().toString());
        assertEquals(URL, System.getProperty("smartstock.tv.https.jdbc"));
        IsolatedHttpsProfile.initialize();
        new DatabaseConfig(DatabaseMode.SERVER, URL, "tv_test", "", "127.0.0.1", 56574, 941, 60).save();
        var test = new DeckersTvHttpsTest();
        test.seed();
        ServerRoleGuard.update("PRIMARY");
        var tls = LanTlsIdentity.loadOrCreate();
        var server = LanHttpsTransport.create(new InetSocketAddress("127.0.0.1", 0), tls.sslContext());
        try {
            var constructor = LanApiServer.class.getDeclaredConstructor(HttpsServer.class, LanTlsIdentity.class,
                    LanDiscoveryService.class);
            constructor.setAccessible(true);
            var routes = LanApiServer.class.getDeclaredMethod("installRoutes");
            routes.setAccessible(true);
            routes.invoke(constructor.newInstance(server, tls, null));
            server.start();
            var trust = KeyStore.getInstance("PKCS12");
            trust.load(null);
            try (var cert = Files.newInputStream(home.resolve(".smartstock/lan-api.cer"))) {
                trust.setCertificateEntry("tv", CertificateFactory.getInstance("X.509").generateCertificate(cert));
            }
            var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tm.init(trust);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, tm.getTrustManagers(), null);
            test.client = HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(5)).build();
            test.base = URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/v1/tv/");
            test.exercise();
        } finally {
            server.stop(0);
        }
    }

    private void seed() throws Exception {
        try (var db = DriverManager.getConnection(URL, "tv_test", ""); var sql = db.createStatement()) {
            SchemaContractService.installLocalBaseline(db);
            sql.execute("""
                INSERT INTO locations(location_id,name,receipt_store_code) VALUES (941,'TV fixture','0941');
                INSERT INTO products(product_id,name,sku,price) VALUES (941,'Paints','TV941',2000);
                INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES (941,941,5);
                INSERT INTO roles(role_id,role_name) VALUES (941,'TV editor'), (942,'TV viewer');
                INSERT INTO permissions(permission_id,permission_key)
                    SELECT 9941,'VIEW_INVENTORY' WHERE NOT EXISTS (SELECT FROM permissions WHERE permission_key='VIEW_INVENTORY');
                INSERT INTO permissions(permission_id,permission_key)
                    SELECT 9942,'EDIT_ITEM' WHERE NOT EXISTS (SELECT FROM permissions WHERE permission_key='EDIT_ITEM');
                INSERT INTO role_permissions(role_id,permission_id)
                    SELECT 941,permission_id FROM permissions WHERE permission_key IN ('VIEW_INVENTORY','EDIT_ITEM')
                    UNION ALL SELECT 942,permission_id FROM permissions WHERE permission_key='VIEW_INVENTORY';
                INSERT INTO users(user_id,username,full_name,role_id,is_active)
                    VALUES (941,'tv-edit','TV editor',941,true),(942,'tv-view','TV viewer',942,true);
                INSERT INTO user_locations(user_id,location_id) VALUES (941,941),(942,941);
                INSERT INTO devices(device_id,installation_id,device_name,is_approved,last_store_id,
                        api_credential_hash,api_credential_expires_at) VALUES
                    (gen_random_uuid(),'tv-a','Till',true,941,'%s',now()+interval '10 minutes'),
                    (gen_random_uuid(),'tv-b','Player',true,941,'%s',now()+interval '10 minutes');
                INSERT INTO lan_api_sessions(session_hash,device_id,user_id,location_id,expires_at,absolute_expires_at,auth_source)
                    SELECT v.hash,d.device_id,v.id,941,now()+interval '5 minutes',now()+interval '10 minutes','LOCAL_CACHE'
                    FROM devices d CROSS JOIN (VALUES (941,'%s'),(942,'%s')) AS v(id,hash)
                    WHERE d.installation_id='tv-a';
                """.formatted(LanSecurity.sha256(till), LanSecurity.sha256(mini),
                    LanSecurity.sha256(manager), LanSecurity.sha256(viewer)));
        }
    }

    private void exercise() throws Exception {
        JsonObject play = new JsonObject();
        play.addProperty("output", "Display2");
        play.addProperty("format", "ad_landscape");
        assertFalse(post("play", mini, null, play, 200).get("enabled").getAsBoolean());
        post("screens", mini, null, new JsonObject(), 401);
        var screens = post("screens", till, viewer, new JsonObject(), 200).getAsJsonArray("screens");
        assertEquals(1, screens.size());
        var target = JSON.fromJson(screens.get(0), TvScreen.class);
        assertFalse(target.local());
        var style = new DeckersTvStyle(DeckersTvStyle.Design.POP, null, null, true, true, "In store");
        var list = new TvPlaylist(null, "TV fixture", List.of(941), 0);
        post("playlist", till, viewer, list, 403);
        var saved = JSON.fromJson(post("playlist", till, manager, list, 200), TvPlaylist.class);
        var config = new TvSettings(target.id(), "Window", List.of(), 6, true, target.revision(), false,
                saved.id(), saved.revision(), style);
        post("configure", till, viewer, config, 403);
        post("configure", till, manager, config, 200);
        post("configure", till, manager, config, 409);
        var invalid = JSON.toJsonTree(config).getAsJsonObject();
        invalid.getAsJsonObject("style").addProperty("caption", "x".repeat(61));
        post("configure", till, manager, invalid, 400);
        JsonObject image = play.deepCopy();
        image.addProperty("reference", "smartstock-asset:" + UUID.randomUUID());
        post("image", mini, null, image, 403);
        post("remove-playlist", till, viewer, saved, 403);
        post("remove-playlist", till, manager, saved, 409);
        assertTrue(post("preview", till, viewer, play, 200).getAsJsonArray("ads").isEmpty());
        var data = JSON.fromJson(post("play", mini, null, play, 200), TvPlayback.class);
        assertEquals(style, data.style());
        assertEquals(941, data.ads().get(0).productId());
        assertFalse(post("play", till, null, play, 200).get("enabled").getAsBoolean());
        play.addProperty("known", data.contentTag());
        play.add("report", JSON.toJsonTree(new TvReport(TvState.PLAYING, data.revision(),
                data.ads().get(0), false, 3, 1080, 1920)));
        assertTrue(post("play", mini, null, play, 200).get("unchanged").getAsBoolean());
        var latest = JSON.fromJson(post("screens", till, viewer, new JsonObject(), 200).get("screens"), TvScreen[].class);
        assertEquals(2, latest.length);
        var now = java.util.Arrays.stream(latest).filter(s -> s.id().equals(target.id())).findFirst().orElseThrow().now();
        assertEquals(3, now.cue());
        assertEquals(9.0/16, now.aspect());
        assertEquals(data.ads().get(0), now.ad());
        try (var db = DriverManager.getConnection(URL, "tv_test", ""); var sql = db.createStatement()) {
            sql.executeUpdate("UPDATE inventory SET quantity_on_hand=0 WHERE product_id=941");
        }
        var empty = JSON.fromJson(post("play", mini, null, play, 200), TvPlayback.class);
        assertTrue(empty.enabled());
        assertTrue(empty.ads().isEmpty());
    }

    private JsonObject post(String path, String device, String session, Object body, int status) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(10))
                .header("X-SmartStock-Device", device).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body)));
        if (session != null) request.header("Authorization", "Bearer " + session);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), path);
        return status == 200 ? JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("data") : null;
    }
}
