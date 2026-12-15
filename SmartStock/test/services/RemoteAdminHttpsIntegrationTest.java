package services;

import com.sun.net.httpserver.HttpsServer;
import data.DB;
import data.DatabaseConfig;
import data.DatabaseMode;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import utils.SecureCredentialStore;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in loopback gateway and remote desktop in separate JVMs, with no shared credentials. */
@EnabledIf("configured")
class RemoteAdminHttpsIntegrationTest {
    private static final String PG_BIN = "smartstock.test.remoteAdminPgBin";
    private static final String TEST_JDBC = "smartstock.test.remoteAdminJdbc";

    static boolean configured() {
        return System.getProperty(PG_BIN) != null || System.getProperty(TEST_JDBC) != null;
    }

    @ParameterizedTest(name = "Remote Admin over HTTPS, mode = {0}")
    @ValueSource(strings = {"standalone", "normal", "relay"})
    void gatewayPairingSessionsAndStoreBoundaries(String mode, @TempDir Path folder) throws Exception {
        String bin = System.getProperty(PG_BIN);
        if (bin == null) {
            String admin = System.getProperty(TEST_JDBC);
            assertTrue(admin.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/smartstock_remote_test"));
            runFixture(folder, mode, admin, "");
            return;
        }
        // Windows and Mac release checks can run without any installed database service.
        Path cluster = folder.resolve("pgdata");
        String password = UUID.randomUUID().toString();
        Path secret = Files.writeString(folder.resolve("pg-password"), password);
        String suffix = File.separatorChar == '\\' ? ".exe" : "";
        Path pgCtl = Path.of(bin, "pg_ctl" + suffix);
        runPg(folder, Path.of(bin, "initdb" + suffix), "-D", cluster.toString(), "-U", "postgres",
                "--auth=scram-sha-256", "--pwfile=" + secret, "--encoding=UTF8", "--no-locale", "--no-sync");
        Files.delete(secret);
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        try {
            runPg(folder, pgCtl, "-D", cluster.toString(), "-l", folder.resolve("postgres.log").toString(),
                    "-o", "-h 127.0.0.1 -p " + port + " -F -c unix_socket_directories= -c max_locks_per_transaction=512",
                    "-w", "-t", "30", "start");
            runFixture(folder, mode, "jdbc:postgresql://127.0.0.1:" + port + "/postgres", password);
        } finally {
            if (Files.exists(cluster.resolve("postmaster.pid"))) {
                runPg(folder, pgCtl, "-D", cluster.toString(), "-m", "fast", "-w", "-t", "30", "stop");
            }
        }
    }

    private static void runPg(Path folder, Path tool, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(tool.toString());
        command.addAll(List.of(args));
        Path log = folder.resolve("control.log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "PostgreSQL test tool timed out");
            if (process.exitValue() != 0) fail(tool.getFileName() + " failed: " + new String(Files.readAllBytes(log)));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    private static void runFixture(Path folder, String mode, String admin, String password) throws Exception {
        String name = "remote_fixture_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection root = DriverManager.getConnection(admin, "postgres", password); Statement sql = root.createStatement()) {
            sql.execute("CREATE DATABASE " + name);
            try {
                String url = admin.substring(0, admin.lastIndexOf('/') + 1) + name;
                Process gateway = child(folder, "gateway", url, mode)
                        .redirectOutput(ProcessBuilder.Redirect.INHERIT).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                try {
                    try (var out = new PrintWriter(gateway.getOutputStream(), true)) {
                        out.println(password);
                    }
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

    private static ProcessBuilder child(Path folder, String role, String target, String mode) throws Exception {
        Path home = Files.createDirectories(folder.resolve("remote-test-" + role));
        String java = Files.isExecutable(Path.of(System.getProperty("java.home"), "bin", "java.exe"))
                ? "java.exe" : "java";
        ProcessBuilder child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-Duser.home=" + home, "-Djava.awt.headless=true", "-Dsmartstock.environment=development",
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                RemoteAdminHttpsIntegrationTest.class.getName(), role, target, mode);
        child.environment().keySet().removeIf(k -> k.startsWith("SMARTSTOCK_") || k.startsWith("SUPABASE_")
                || Set.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(k));
        return child;
    }

    public static void main(String[] args) throws Exception {
        assertEquals(3, args.length);
        assertTrue(Set.of("gateway", "desktop").contains(args[0]));
        Path home = Path.of(System.getProperty("user.home"));
        assertEquals("remote-test-" + args[0], home.getFileName().toString());
        IsolatedHttpsProfile.initialize();
        String mode = args[2];
        if ("gateway".equals(args[0])) gateway(home, args[1], mode);
        else desktop(home, Integer.parseInt(args[1]), mode);
    }

    private static void gateway(Path home, String url, String mode) throws Exception {
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/remote_fixture_[0-9a-f]{32}"));
        System.setProperty("smartstock.remote.gateway", Boolean.toString(mode.equals("standalone")));
        String password = new BufferedReader(new InputStreamReader(System.in)).readLine();
        new DatabaseConfig(DatabaseMode.SERVER, url, "postgres", password, "127.0.0.1",
                java.net.URI.create(url.substring(5)).getPort(), 901, 60).save();
        System.setProperty("smartstock.db.url", "jdbc:postgresql://other.invalid:5432/store");
        try {
            assertEquals("28000", assertThrows(SQLException.class, DB::getConnection).getSQLState());
        } finally {
            System.clearProperty("smartstock.db.url");
        }
        try (Connection db = DriverManager.getConnection(url, "postgres", password); Statement sql = db.createStatement()) {
            SchemaContractService.installLocalBaseline(db);
            sql.execute("INSERT INTO locations(location_id,name) VALUES(901,'Alpha'),(902,'Beta'),(903,'Other')");
            sql.execute("""
                    INSERT INTO remote_admin_commands(command_id, location_id, operation, status)
                    SELECT gen_random_uuid(), location_id, 'fixture-' || location_id, 'APPLIED_STORE'
                    FROM locations WHERE location_id IN (901, 902, 903)
                    """);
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
            var api = (LanApiServer) constructor.newInstance(server, tls, null);
            if (mode.equals("relay")) {
                UUID nonce = UUID.randomUUID();
                var verifier = java.security.Signature.getInstance("SHA256withRSA");
                try (var file = Files.newInputStream(home.resolve(".smartstock/lan-api.cer"))) {
                    verifier.initVerify(CertificateFactory.getInstance("X.509").generateCertificate(file));
                }
                verifier.update(("SmartStock Remote Admin v1\nremote.deckers.gy\n1\n" + nonce)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                assertTrue(verifier.verify(Base64.getDecoder().decode(LanTlsIdentity.signRemoteChallenge(nonce))));
                var fenced = new RemoteAdminExchange("/v1/health", "", "", "");
                ServerRoleGuard.update("FENCED");
                api.remoteRequest(fenced);
                assertEquals(503, fenced.getResponseCode());
                ServerRoleGuard.update("PRIMARY");
                server.createContext("/", exchange -> {
                    var headers = exchange.getRequestHeaders();
                    var remote = new RemoteAdminExchange(exchange.getRequestURI().getPath(),
                            Objects.toString(headers.getFirst("X-SmartStock-Device"), ""),
                            Objects.toString(headers.getFirst("Authorization"), ""),
                            new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                    api.remoteRequest(remote);
                    byte[] bytes = remote.json().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(remote.getResponseCode(), bytes.length);
                    try (var response = exchange.getResponseBody()) { response.write(bytes); }
                });
            } else {
                routes.invoke(api);
            }
            server.start();
            try {
                var client = child(home.getParent(), "desktop", Integer.toString(server.getAddress().getPort()), mode);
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
                            SELECT d.last_store_id, count(*) AS grants, count(DISTINCT s.session_hash) AS tokens,
                                   count(DISTINCT s.auth_source) AS proofs,
                                   count(DISTINCT s.absolute_expires_at) AS deadlines,
                                   count(*) FILTER (WHERE s.revoked_at IS NULL) AS live,
                                   max(s.location_id) FILTER (WHERE s.revoked_at IS NULL) AS current_store
                            FROM lan_api_sessions s JOIN devices d USING(device_id)
                            WHERE s.user_id = 901 AND d.access_mode = 'REMOTE_ADMIN'
                            GROUP BY d.device_id, d.last_store_id
                            """)) {
                        assertTrue(check.next());
                        assertEquals(901, check.getInt("last_store_id"));
                        assertEquals(4, check.getInt("grants"));
                        assertEquals(4, check.getInt("tokens"));
                        assertEquals(1, check.getInt("proofs"));
                        assertEquals(1, check.getInt("deadlines"));
                        assertEquals(1, check.getInt("live"));
                        assertEquals(902, check.getInt("current_store"));
                        assertFalse(check.next());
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

    private static void desktop(Path home, int port, String mode) throws Exception {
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
        if (!mode.equals("normal")) {
            LanApiClient.saveConnectionSettings(remote.withMode(DatabaseMode.CLIENT));
            assertEquals("REMOTE_ADMIN_REQUIRED", assertThrows(LanApiClient.LanApiException.class,
                    () -> LanApiClient.pairOnce(phrase)).code());
            LanApiClient.saveConnectionSettings(remote);
        }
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
        for (String platform : List.of("windows", "mac")) {
            assertEquals("CLOUD_NOT_CONFIGURED", assertThrows(LanApiClient.LanApiException.class,
                    () -> LanApiClient.loadLatestAppRelease(platform)).code());
        }
        assertEquals(List.of(901, 902), LanApiClient.loadRemoteStores().stream()
                .map(LanApiClient.RemoteStore::locationId).toList());
        assertEquals("STORE_ACCESS_DENIED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.switchRemoteStore(903)).code());
        assertCommandScope(901);
        var switched = login;
        for (int destination : List.of(902, 901, 902)) {
            var previous = switched;
            switched = LanApiClient.switchRemoteStore(destination);
            assertEquals(destination, switched.user().locationId());
            assertEquals(login.user().userId(), switched.user().userId());
            assertEquals(901, DatabaseConfig.load().locationId());
            denied("/v1/sessions/stores", previous, 401, "SESSION_INVALID");
            assertEquals(destination, LanApiClient.refreshSession().getAsJsonObject("user").get("locationId").getAsInt());
            assertCommandScope(destination);
        }
        assertThrows(IllegalStateException.class,
                () -> RemoteAdminPolicy.requireClientOperationAllowed(StudioDocumentQueue.PATH));
        // Send directly over HTTPS to exercise the server independently of Swing and client guards.
        if (mode.equals("relay")) {
            for (String path : List.of(StudioDocumentQueue.PATH, "/v1/cash/drawer/open", "/v1/products/merge",
                    "/v1/devices/local-claim", "/v1/studio/models/install", "/v1/devices/lan-support")) {
                denied(path, switched, 403, "REMOTE_OPERATION_DENIED");
            }
        } else {
            denied(StudioDocumentQueue.PATH, switched, 403, "PHYSICAL_STORE_ACCESS_REQUIRED");
            denied("/v1/cash/drawer/open", switched, 403, "PHYSICAL_STORE_ACCESS_REQUIRED");
            denied("/v1/products/merge", switched, 409, "STORE_OFFLINE_CURRENT_STATE_REQUIRED");
        }
        assertEquals(2, LanApiClient.studioModels(false).getAsJsonArray("models").size());
        System.out.println("AWAIT_ROLE_CHANGE");
        assertEquals("ROLE_CHANGED", in.readLine());
        if (!mode.equals("relay")) assertEquals("ADMIN_REQUIRED", assertThrows(LanApiClient.LanApiException.class,
                () -> LanApiClient.installStudioModel(StudioQuality.FAST)).code());
        assertCommandScope(902);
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

    private static void assertCommandScope(int locationId) throws Exception {
        assertEquals(List.of("fixture-" + locationId), LanApiClient.loadRemoteCommands().stream()
                .map(LanApiClient.RemoteCommand::operation).toList());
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
