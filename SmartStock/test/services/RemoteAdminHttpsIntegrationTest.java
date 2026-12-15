package services;

import com.sun.net.httpserver.HttpsServer;
import data.DB;
import data.DatabaseConfig;
import data.DatabaseMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import utils.SecureCredentialStore;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.PreferencesFactory;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in loopback gateway and remote desktop in separate JVMs, with no shared credentials. */
@EnabledIfSystemProperty(named = "smartstock.test.remoteAdminJdbc",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/smartstock_remote_test")
class RemoteAdminHttpsIntegrationTest {
    @Test
    void gatewayPairingSessionsAndStoreBoundaries(@TempDir Path folder) throws Exception {
        String admin = System.getProperty("smartstock.test.remoteAdminJdbc");
        String name = "remote_fixture_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection root = DriverManager.getConnection(admin, "postgres", ""); Statement sql = root.createStatement()) {
            sql.execute("CREATE DATABASE " + name);
            try {
                Process gateway = child(folder, "gateway", admin.replace("smartstock_remote_test", name))
                        .inheritIO().start();
                try {
                    assertTrue(gateway.waitFor(120, TimeUnit.SECONDS), "Gateway fixture timed out");
                    assertEquals(0, gateway.exitValue(), "Remote Admin fixture failed");
                } finally {
                    gateway.descendants().forEach(ProcessHandle::destroyForcibly);
                    gateway.destroyForcibly().waitFor();
                }
            } finally {
                sql.execute("DROP DATABASE " + name + " WITH (FORCE)");
            }
        }
    }

    private static ProcessBuilder child(Path folder, String role, String target) throws Exception {
        Path home = Files.createDirectories(folder.resolve("remote-test-" + role));
        String java = Files.isExecutable(Path.of(System.getProperty("java.home"), "bin", "java.exe"))
                ? "java.exe" : "java";
        ProcessBuilder child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-Duser.home=" + home, "-Djava.awt.headless=true", "-Dsmartstock.environment=development",
                "-Djava.util.prefs.PreferencesFactory=" + MemoryPreferencesFactory.class.getName(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                RemoteAdminHttpsIntegrationTest.class.getName(), role, target);
        child.environment().keySet().removeIf(k -> k.startsWith("SMARTSTOCK_") || k.startsWith("SUPABASE_")
                || Set.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(k));
        return child;
    }

    /** The macOS preferences backend otherwise shares this Mac's real installation ID. */
    public static final class MemoryPreferencesFactory implements PreferencesFactory {
        private final MemoryPreferences root = new MemoryPreferences(null, "");
        public AbstractPreferences systemRoot() { return root; }
        public AbstractPreferences userRoot() { return root; }
    }

    private static final class MemoryPreferences extends AbstractPreferences {
        private final Map<String, String> values = new HashMap<>();
        private final Map<String, MemoryPreferences> children = new HashMap<>();
        private MemoryPreferences(MemoryPreferences parent, String name) { super(parent, name); }
        protected String getSpi(String key) { return values.get(key); }
        protected void putSpi(String key, String value) { values.put(key, value); }
        protected void removeSpi(String key) { values.remove(key); }
        protected void removeNodeSpi() { values.clear(); children.clear(); }
        protected String[] keysSpi() { return values.keySet().toArray(String[]::new); }
        protected String[] childrenNamesSpi() { return children.keySet().toArray(String[]::new); }
        protected AbstractPreferences childSpi(String name) {
            return children.computeIfAbsent(name, key -> new MemoryPreferences(this, key));
        }
        protected void syncSpi() { }
        protected void flushSpi() { }
    }

    public static void main(String[] args) throws Exception {
        assertEquals(2, args.length);
        assertTrue(Set.of("gateway", "desktop").contains(args[0]));
        Path home = Path.of(System.getProperty("user.home"));
        assertEquals("remote-test-" + args[0], home.getFileName().toString());
        // Initialize the JDK's native socket implementation before selecting the
        // owner-only file credential backend, never the desktop Keychain.
        java.nio.channels.SocketChannel.open().close();
        System.setProperty("os.name", "Linux");
        if ("gateway".equals(args[0])) gateway(home, args[1]);
        else desktop(home, Integer.parseInt(args[1]));
    }

    private static void gateway(Path home, String url) throws Exception {
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/remote_fixture_[0-9a-f]{32}"));
        System.setProperty("smartstock.remote.gateway", "true");
        new DatabaseConfig(DatabaseMode.SERVER, url, "postgres", "", "127.0.0.1",
                java.net.URI.create(url.substring(5)).getPort(), 901, 60).save();
        try (Connection db = DriverManager.getConnection(url, "postgres", ""); Statement sql = db.createStatement()) {
            SchemaContractService.installLocalBaseline(db);
            sql.execute("INSERT INTO locations(location_id,name) VALUES(901,'Alpha'),(902,'Beta'),(903,'Other')");
            sql.execute("INSERT INTO users(user_id,username,full_name,badge_id,role_id,is_active) "
                    + "VALUES(901,'remote-test','Remote Test','AB901',1,true)");
            sql.execute("INSERT INTO user_locations(user_id,location_id) VALUES(901,901),(901,902)");
            LocalAuthCacheService.saveEmployeePin(db, new LocalAuthCacheService.CachedUser(901, "remote-test",
                    "Remote Test", null, "AB901", "ADMIN", 901, "Alpha", ""), "135791".toCharArray());
            ServerRoleGuard.update("PRIMARY");
            var tls = LanTlsIdentity.loadOrCreate();
            HttpsServer server = LanHttpsTransport.create(new InetSocketAddress("127.0.0.1", 0), tls.sslContext());
            var constructor = LanApiServer.class.getDeclaredConstructor(HttpsServer.class, LanTlsIdentity.class,
                    LanDiscoveryService.class);
            constructor.setAccessible(true);
            var routes = LanApiServer.class.getDeclaredMethod("installRoutes");
            routes.setAccessible(true);
            routes.invoke(constructor.newInstance(server, tls, null));
            server.start();
            try {
                var client = child(home.getParent(), "desktop", Integer.toString(server.getAddress().getPort()));
                Files.copy(home.resolve(".smartstock/lan-api.cer"), home.resolveSibling("remote-test-desktop/gateway.cer"));
                Process process = client.redirectError(ProcessBuilder.Redirect.INHERIT).start();
                try (var out = new PrintWriter(process.getOutputStream(), true);
                     var in = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    out.println(tls.currentPairingPhrase());
                    await(in, "AWAIT_APPROVAL");
                    assertEquals(1, sql.executeUpdate("UPDATE devices SET is_approved=true, last_store_id=NULL WHERE access_mode='REMOTE_ADMIN' "
                            + "AND NOT is_approved AND last_store_id=901"));
                    out.println("APPROVED");
                    await(in, "AWAIT_ROLE_CHANGE");
                    assertEquals(1, sql.executeUpdate("UPDATE users SET role_id=2 WHERE user_id=901"));
                    out.println("ROLE_CHANGED");
                    await(in, "AWAIT_REVOCATION");
                    try (var check = sql.executeQuery("""
                            SELECT d.last_store_id, a.auth_source = b.auth_source AS same_proof,
                                   a.absolute_expires_at = b.absolute_expires_at AS same_deadline
                            FROM lan_api_sessions a JOIN lan_api_sessions b USING(device_id, user_id)
                            JOIN devices d USING(device_id)
                            WHERE a.location_id=901 AND b.location_id=902
                              AND a.revoked_at IS NOT NULL AND b.revoked_at IS NULL
                            """)) {
                        assertTrue(check.next());
                        assertEquals(901, check.getInt(1));
                        assertTrue(check.getBoolean(2));
                        assertTrue(check.getBoolean(3));
                    }
                    assertEquals(1, sql.executeUpdate("DELETE FROM user_locations WHERE user_id=901 AND location_id=902"));
                    out.println("REVOKED");
                    assertTrue(process.waitFor(30, TimeUnit.SECONDS));
                    assertEquals(0, process.exitValue());
                } finally {
                    process.destroyForcibly().waitFor();
                }
            } finally {
                server.stop(0);
            }
        }
    }

    private static void await(BufferedReader in, String signal) throws IOException {
        String line;
        while ((line = in.readLine()) != null) if (signal.equals(line)) return;
        fail("Desktop exited before " + signal);
    }

    private static void desktop(Path home, int port) throws Exception {
        var in = new BufferedReader(new InputStreamReader(System.in));
        String phrase = in.readLine();
        LanApiClient.saveConnectionSettings(
                new DatabaseConfig(DatabaseMode.REMOTE_ADMIN, "", "", "", "127.0.0.1", port, 999, 60));
        assertNull(DatabaseConfig.load().locationId());
        assertThrows(javax.net.ssl.SSLHandshakeException.class, LanApiClient::checkHealth);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        try (var cert = Files.newInputStream(home.resolve("gateway.cer"))) {
            trust.setCertificateEntry("gateway", CertificateFactory.getInstance("X.509").generateCertificate(cert));
        }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        var context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), null);
        SSLContext.setDefault(context);
        assertTrue(LanApiClient.checkHealth().online());
        assertThrows(IllegalStateException.class, () -> LanApiClient.pairOnce("incorrect phrase"));
        assertNull(DatabaseConfig.load().locationId());
        assertEquals("PHYSICAL_STORE_ACCESS_REQUIRED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.pairOnce(phrase, "Simulated register recovery")).code());
        DatabaseConfig remote = DatabaseConfig.load();
        LanApiClient.saveConnectionSettings(remote.withMode(DatabaseMode.CLIENT));
        assertEquals("REMOTE_ADMIN_REQUIRED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.pairOnce(phrase)).code());
        LanApiClient.saveConnectionSettings(remote);
        assertEquals("PENDING_APPROVAL", LanApiClient.pairOnce(phrase).status());
        assertFalse(LanApiClient.claimApprovedCredential());
        assertFalse(LanApiClient.isPaired());
        System.out.println("AWAIT_APPROVAL");
        assertEquals("APPROVED", in.readLine());
        assertTrue(LanApiClient.claimApprovedCredential());
        DatabaseConfig.load().withLocationId(null).save();
        LanApiClient.syncDeviceMetadata();
        var config = DatabaseConfig.load();
        assertEquals(901, config.locationId());
        assertEquals("", config.jdbcUrl());
        assertEquals("", config.dbUser());
        assertEquals("", config.dbPassword());
        assertEquals("28000", assertThrows(SQLException.class, DB::getConnection).getSQLState());
        assertEquals("LOGIN_FAILED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.loginWithCredentials("AB901", "000000".toCharArray(), 901)).code());
        var login = LanApiClient.loginWithCredentials("AB901", "135791".toCharArray(), 901);
        assertEquals(901, login.user().locationId());
        assertEquals("CLOUD_NOT_CONFIGURED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.loadLatestAppRelease("mac")).code());
        assertEquals(List.of(901, 902), LanApiClient.loadRemoteStores().stream()
                .map(LanApiClient.RemoteStore::locationId).toList());
        assertEquals("STORE_ACCESS_DENIED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.switchRemoteStore(903)).code());
        var switched = LanApiClient.switchRemoteStore(902);
        assertEquals(902, switched.user().locationId());
        denied("/v1/sessions/stores", login, 401, "SESSION_INVALID");
        assertEquals(902, LanApiClient.refreshSession().getAsJsonObject("user").get("locationId").getAsInt());
        assertTrue(LanApiClient.loadRemoteCommands().isEmpty());
        // Send directly over HTTPS to exercise the server independently of Swing and client guards.
        denied("/v1/cash/drawer/open", switched, 403, "PHYSICAL_STORE_ACCESS_REQUIRED");
        denied("/v1/products/merge", switched, 409, "STORE_OFFLINE_CURRENT_STATE_REQUIRED");
        assertEquals(2, LanApiClient.studioModels(false).getAsJsonArray("models").size());
        System.out.println("AWAIT_ROLE_CHANGE");
        assertEquals("ROLE_CHANGED", in.readLine());
        assertEquals("ADMIN_REQUIRED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.installStudioModel(StudioQuality.FAST)).code());
        assertTrue(LanApiClient.loadRemoteCommands().isEmpty());
        System.out.println("AWAIT_REVOCATION");
        assertEquals("REVOKED", in.readLine());
        assertEquals("STORE_ACCESS_DENIED", assertThrows(LanApiClient.LanApiException.class,
                LanApiClient::loadRemoteCommands).code());
        LanApiClient.saveConnectionSettings(remote.withLocationId(999));
        assertTrue(LanApiClient.isPaired());
        assertEquals(901, DatabaseConfig.load().locationId());
        LanApiClient.saveConnectionSettings(new DatabaseConfig(DatabaseMode.REMOTE_ADMIN,
                "", "", "", "localhost", port, 901, 60));
        assertFalse(LanApiClient.isPaired());
        assertNull(DatabaseConfig.load().locationId());
    }

    private static void denied(String route, LanApiClient.LoginResult login, int status, String code) throws Exception {
        var request = HttpRequest.newBuilder(LanApiClient.baseUri().resolve(route)).timeout(Duration.ofSeconds(10))
                .header("X-SmartStock-Device", SecureCredentialStore.read(DeviceCredentialService.LAN_API_TOKEN_SECRET))
                .header("Authorization", "Bearer " + login.sessionToken()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), route);
        assertTrue(response.body().contains(code), route);
    }
}
