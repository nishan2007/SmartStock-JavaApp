package services;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import Receipt.ReceiptData;
import Receipt.ReceiptItem;
import Receipt.CustomOrderSlipData;
import data.DatabaseConfig;
import data.DatabaseMode;
import data.EnvironmentProfile;
import models.DeviceInfo;
import models.CashDrawer;
import models.CashDrawerAssignment;
import models.CashDrawerHandover;
import models.CashDrawerSession;
import models.ManagedDevice;
import models.DeviceSessionRecord;
import utils.DeviceUtils;
import utils.SecureCredentialStore;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.URI;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.Set;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.math.BigDecimal;
import java.sql.Timestamp;
import ui.helpers.BlockingCallGuard;
import ui.helpers.PerformanceDiagnostics;
import ui.helpers.SessionDataCache;
import ui.helpers.UiTaskRunner;

/** Credential-free desktop client for the named SmartStock LAN and remote-gateway operations. */
public final class LanApiClient {
    private static final Gson GSON = LanJson.create();
    private static final Set<String> REMOTE_OVERRIDE_MUTATIONS = Set.of(
            "/v1/sales/refund", "/v1/custom-orders/create", "/v1/custom-orders/workflow/update",
            "/v1/custom-orders/media/update", "/v1/custom-orders/cross-store", "/v1/quotations/update",
            "/v1/inventory/receive", "/v1/time-clock/punch", "/v1/sales-tasks/update");
    private static final String API_SESSION_SECRET = EnvironmentProfile.active().secretKey("lan-api-employee-session");
    private static final String API_TOKEN_EXPIRES_SECRET = EnvironmentProfile.active().secretKey("lan-api-device-token-expires");
    private static final String API_HOST_SECRET = EnvironmentProfile.active().secretKey("lan-api-server-host");
    private static final String API_PORT_SECRET = EnvironmentProfile.active().secretKey("lan-api-server-port");
    private static final String TRANSFER_STATE_SECRET = EnvironmentProfile.active().secretKey("register-transfer-state");
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final Duration IMAGE_UPLOAD_TIMEOUT = Duration.ofSeconds(90);
    private static final Object TRANSPORT_LOCK = new Object();
    private static volatile URI cachedBaseUri;
    private static volatile String cachedFingerprint;
    private static volatile String cachedDeviceToken;
    private static volatile String cachedEmployeeSession;
    private static volatile HttpClient cachedPinnedClient;
    private static volatile HttpClient cachedBootstrapClient;
    private static final AtomicBoolean CONNECTION_LOSS_REPORTED = new AtomicBoolean();
    private static volatile Runnable connectionLossHandler = () -> { };

    private LanApiClient() {
    }

    /** Installs the remote-admin shell response to a confirmed gateway outage. */
    public static void setConnectionLossHandler(Runnable handler) {
        connectionLossHandler = handler == null ? () -> { } : handler;
    }

    public static URI baseUri() {
        URI existing = cachedBaseUri;
        if (existing != null) return existing;
        DatabaseConfig config = DatabaseConfig.load();
        boolean remote = config.mode() == DatabaseMode.REMOTE_ADMIN;
        int savedPort = parsePort(SecureCredentialStore.read(API_PORT_SECRET),
                remote ? config.serverPort() : LanApiServer.DEFAULT_PORT);
        int port = Integer.getInteger("smartstock.lan.api.port", savedPort);
        String host = remote ? configuredServerHost() : resolvableServerHost(configuredServerHost());
        URI resolved = URI.create("https://" + host + ":" + port);
        cachedBaseUri = resolved;
        SessionDataCache.setEndpoint(resolved.toString());
        return resolved;
    }

    private static String configuredServerHost() {
        String savedHost = SecureCredentialStore.read(API_HOST_SECRET);
        return System.getProperty("smartstock.lan.api.host",
                savedHost == null ? DatabaseConfig.load().serverHost() : savedHost);
    }

    private static String resolvableServerHost(String host) {
        return resolvableServerHost(host, name -> {
            try { InetAddress.getAllByName(name); return true; }
            catch (java.net.UnknownHostException ex) { return false; }
        });
    }

    static String resolvableServerHost(String host, java.util.function.Predicate<String> resolves) {
        if (host == null) return null;
        String clean = host.trim();
        // Generated server certificates cover both the computer name and its .local alias.
        // Windows networks do not always provide multicast DNS for the latter.
        if (clean.toLowerCase(Locale.ROOT).endsWith(".local") && !resolves.test(clean)) {
            String computerName = clean.substring(0, clean.length() - 6);
            if (!computerName.isBlank() && resolves.test(computerName)) return computerName;
        }
        return clean;
    }

    /** Saves the administrator-selected LAN service endpoint without storing any database credential. */
    public static void configureEndpoint(String host, int port) throws Exception {
        configureEndpoint(host, port, DatabaseConfig.load().mode());
    }

    /** Save explicit setup changes separately from updates to server-assigned location metadata. */
    public static synchronized void saveConnectionSettings(DatabaseConfig config) throws Exception {
        DatabaseConfig previous = DatabaseConfig.load();
        if (config.mode() == DatabaseMode.SERVER) {
            if (previous.mode() == DatabaseMode.REMOTE_ADMIN) clearServerTrust();
        } else {
            String host = config.serverHost();
            int port = config.serverPort();
            configureEndpoint(host, port, config.mode());
            if (config.mode() == DatabaseMode.REMOTE_ADMIN) {
                // The gateway assigns the first store. Ignore hidden or stale location fields.
                config = config.withLocationId(requiresReenrollment(previous, config.mode(), host, port)
                        ? null : previous.locationId());
            }
        }
        config.save();
    }

    static synchronized void configureEndpoint(String host, int port, DatabaseMode mode) throws Exception {
        String cleanHost = host == null ? "" : host.trim();
        validateEndpoint(cleanHost, port);
        DatabaseConfig previous = DatabaseConfig.load();
        // A public HTTPS certificate authenticates a hostname, not a specific
        // SmartStock installation. Never forward a device or employee token
        // to a newly selected gateway or reuse a register as a remote device.
        if (requiresReenrollment(previous, mode, cleanHost, port)) clearServerTrust();
        SecureCredentialStore.write(API_HOST_SECRET, cleanHost);
        SecureCredentialStore.write(API_PORT_SECRET, String.valueOf(port));
        resetTransport(true, false);
    }

    static boolean requiresReenrollment(DatabaseConfig previous, DatabaseMode mode, String host, int port) {
        if (previous.mode() != DatabaseMode.REMOTE_ADMIN && mode != DatabaseMode.REMOTE_ADMIN) return false;
        return previous.mode() != mode || !host.equalsIgnoreCase(previous.serverHost()) || port != previous.serverPort();
    }

    static void validateEndpoint(String host, int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("The SmartStock service port must be between 1 and 65535.");
        }
        try {
            URI endpoint = new URI("https://" + host + ":" + port);
            if (host == null || !host.equalsIgnoreCase(endpoint.getHost()) || endpoint.getPort() != port) {
                throw new IllegalArgumentException("Enter only the SmartStock server hostname or IP address.");
            }
        } catch (java.net.URISyntaxException ex) {
            throw new IllegalArgumentException("Enter only the SmartStock server hostname or IP address.", ex);
        }
    }

    public static List<DiscoveredServer> discoverServers() throws Exception {
        List<DiscoveredServer> results = new ArrayList<>();
        byte[] request = LanDiscoveryService.REQUEST.getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(800);
            socket.send(new DatagramPacket(request, request.length,
                    InetAddress.getByName("255.255.255.255"), LanDiscoveryService.DISCOVERY_PORT));
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback()) continue;
                network.getInterfaceAddresses().forEach(address -> {
                    if (address.getBroadcast() == null) return;
                    try {
                        socket.send(new DatagramPacket(request, request.length,
                                address.getBroadcast(), LanDiscoveryService.DISCOVERY_PORT));
                    } catch (Exception ignored) { }
                });
            }
            long deadline = System.nanoTime() + Duration.ofMillis(750).toNanos();
            while (System.nanoTime() < deadline) {
                try {
                    byte[] buffer = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);
                    JsonObject json = JsonParser.parseString(new String(packet.getData(), packet.getOffset(),
                            packet.getLength(), StandardCharsets.UTF_8)).getAsJsonObject();
                    DiscoveredServer advertised = GSON.fromJson(json, DiscoveredServer.class);
                    DiscoveredServer result = discoveredServerAtSource(
                            advertised, packet.getAddress().getHostAddress());
                    if (matchesActiveEnvironment(result)
                            && results.stream().noneMatch(item -> item.host().equals(result.host())
                            && item.port() == result.port())) {
                        results.add(result);
                    }
                } catch (SocketTimeoutException ex) {
                    break;
                }
            }
        }
        return results;
    }

    static DiscoveredServer discoveredServerAtSource(DiscoveredServer advertised, String sourceHost) {
        if (advertised == null) return null;
        // Keep the certificate hostname. The packet address is only a fallback for an
        // older response that omitted its host; replacing DNS with an IP breaks TLS SAN checks.
        String reachableHost = advertised.host() == null || advertised.host().isBlank()
                ? sourceHost : advertised.host();
        return new DiscoveredServer(advertised.service(), reachableHost, advertised.port(),
                advertised.environment(), advertised.locationId(), advertised.storeName(), advertised.storeCode(),
                advertised.computerName(), advertised.serverId(),
                advertised.certificateFingerprint(), advertised.pairingProof(), advertised.previousPairingProof());
    }

    static boolean matchesActiveEnvironment(DiscoveredServer server) {
        if (server == null) return false;
        String environment = server.environment();
        if (environment == null || environment.isBlank()) {
            return EnvironmentProfile.active() == EnvironmentProfile.DEVELOPMENT;
        }
        return EnvironmentProfile.active().id().equalsIgnoreCase(environment.trim());
    }

    public static ServiceHealth checkHealth() throws Exception {
        Probe probe = probeUntrusted(baseUri());
        if (!probe.localSchemaReady()) {
            throw new IllegalStateException("The SmartStock database schema is not ready.");
        }
        return new ServiceHealth(true, probe.certificateFingerprint(), probe.companyName());
    }

    public static boolean isServerReachable(String host,int port,String expectedFingerprint){
        try{
            Probe probe=probeUntrusted(URI.create("https://"+resolvableServerHost(host)+":"+port));
            return expectedFingerprint!=null&&LanSecurity.constantTimeEquals(expectedFingerprint,probe.certificateFingerprint());
        }catch(Exception ex){return false;}
    }

    /**
     * Administrator-only, one-time setup. The phrase must match the server
     * screen before the server certificate is pinned or any secret is sent.
     */
    public static PairingResult pairOnce(String administratorPhrase) throws Exception {
        return pairOnce(administratorPhrase,null);
    }

    public static synchronized PairingResult pairOnce(String administratorPhrase,String emergencyReason) throws Exception {
        String expected = normalizePhrase(administratorPhrase);
        URI endpoint = baseUri();
        Probe probe;
        try {
            probe = probeUntrusted(endpoint);
            if (!matchesPairingProof(expected, probe.certificateFingerprint(), probe.pairingProof(), probe.previousPairingProof())) {
                throw new IllegalStateException("Configured endpoint did not match the pairing phrase.");
            }
        } catch (Exception initialFailure) {
            if (RemoteAdminPolicy.isRemoteAdminClient()) throw initialFailure;
            DiscoveredServer match = discoverServers().stream()
                    .filter(server -> matchesPairingProof(expected, server.certificateFingerprint(),
                            server.pairingProof(), server.previousPairingProof()))
                    .findFirst()
                    .orElseThrow(() -> initialFailure);
            endpoint = URI.create("https://" + match.host() + ":" + match.port());
            probe = probeUntrusted(endpoint);
            SecureCredentialStore.write(API_HOST_SECRET, match.host());
            SecureCredentialStore.write(API_PORT_SECRET, String.valueOf(match.port()));
            resetTransport(true, false);
        }
        if (!matchesPairingProof(expected, probe.certificateFingerprint(), probe.pairingProof(), probe.previousPairingProof())) {
            throw new IllegalStateException("The pairing phrase does not match the SmartStock server.");
        }
        if (!RemoteAdminPolicy.isRemoteAdminClient()) saveServerAssignedLocation(probe.locationId());
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET,
                probe.certificateFingerprint());
        resetTransport(false, false);

        DeviceInfo device = DeviceUtils.collectDeviceInfo();
        String publicKey = DeviceCredentialService.pairingPublicKey();
        JsonObject request = new JsonObject();
        request.addProperty("pairingPhrase", expected);
        request.addProperty("installationId", device.getInstallationId());
        request.addProperty("deviceFingerprint", device.getFingerprint());
        addDeviceMetadata(request, device);
        request.addProperty("accessMode", DatabaseConfig.load().mode().name());
        request.addProperty("publicKey", publicKey);
        if(emergencyReason!=null&&!emergencyReason.isBlank())request.addProperty("emergencyReason",emergencyReason.trim());
        JsonObject data = post(studioClient()?"/v1/studio/devices/enroll":"/v1/devices/enroll", request, false, false);
        saveServerAssignedLocation(data.has("locationId") ? data.get("locationId").getAsInt() : null);
        String challenge = DeviceCredentialService.decryptLanEnvelope(
                data.get("pairingChallengeEnvelope").getAsString());
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_PAIRING_CHALLENGE_SECRET, challenge);
        String status = data.get("status").getAsString();
        if ("APPROVED".equals(status)) {
            claimApprovedCredential();
            clearTransferState();
            return new PairingResult("PAIRED", false);
        }
        if(studioClient()) {
            SecureCredentialStore.delete(DeviceCredentialService.LAN_API_TOKEN_SECRET);
            SecureCredentialStore.delete(API_TOKEN_EXPIRES_SECRET);
            SecureCredentialStore.delete(API_SESSION_SECRET);
            resetTransport(false,true);
        }
        return new PairingResult(status, false);
    }

    /** Exchange register trust for a separate, restricted Studio identity. */
    public static boolean reuseRegisterPairing(java.nio.file.Path registerHome) throws Exception {
        if (!studioClient() || isPaired()
                || SecureCredentialStore.read(DeviceCredentialService.LAN_API_PAIRING_CHALLENGE_SECRET) != null) return false;
        String token = SecureCredentialStore.readRegisterPairing(registerHome, DeviceCredentialService.LAN_API_TOKEN_SECRET);
        String pin = SecureCredentialStore.readRegisterPairing(registerHome, DeviceCredentialService.LAN_API_FINGERPRINT_SECRET);
        String host = SecureCredentialStore.readRegisterPairing(registerHome, API_HOST_SECRET);
        String port = SecureCredentialStore.readRegisterPairing(registerHome, API_PORT_SECRET);
        if (token == null || pin == null || host == null) return false;
        if (port == null) port = String.valueOf(LanApiServer.DEFAULT_PORT);
        configureEndpoint(host, Integer.parseInt(port));
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET, pin);
        resetTransport(false, false);
        DeviceInfo device = DeviceUtils.collectDeviceInfo();
        JsonObject request = new JsonObject();
        request.addProperty("installationId", device.getInstallationId());
        request.addProperty("deviceFingerprint", device.getFingerprint());
        addDeviceMetadata(request, device);
        request.addProperty("publicKey", DeviceCredentialService.pairingPublicKey());
        JsonObject data = post("/v1/studio/devices/from-register", request, false, false,
                Map.of("X-SmartStock-Device", token));
        new DatabaseConfig(DatabaseMode.CLIENT, "", "", "", host, Integer.parseInt(port),
                data.get("locationId").getAsInt(), 60).save();
        saveServerAssignedLocation(data.get("locationId").getAsInt());
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_PAIRING_CHALLENGE_SECRET,
                DeviceCredentialService.decryptLanEnvelope(data.get("pairingChallengeEnvelope").getAsString()));
        return claimApprovedCredential();
    }

    /** Physical-server bootstrap; the endpoint accepts only loopback traffic in SERVER mode. */
    public static boolean ensureLocalServerCredential() throws Exception {
        return ensureLocalServerCredential(false);
    }

    /** Explicit physical-server recovery also refreshes the computer's hardware identity. */
    public static boolean ensureLocalServerCredential(boolean refresh) throws Exception {
        if (DatabaseConfig.load().mode() != data.DatabaseMode.SERVER) return false;
        if (!refresh && isPaired()) return true;
        SecureCredentialStore.write(API_HOST_SECRET, "127.0.0.1");
        SecureCredentialStore.write(API_PORT_SECRET, String.valueOf(LanApiServer.DEFAULT_PORT));
        resetTransport(true, false);
        Probe probe=probeUntrusted(baseUri());
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET,
                probe.certificateFingerprint());
        resetTransport(false, false);
        DeviceInfo device=DeviceUtils.collectDeviceInfo();
        JsonObject request=new JsonObject();
        request.addProperty("installationId",device.getInstallationId());
        request.addProperty("deviceFingerprint",device.getFingerprint());
        addDeviceMetadata(request,device);
        request.addProperty("publicKey",DeviceCredentialService.pairingPublicKey());
        JsonObject data=post("/v1/devices/local-claim",request,false,false);
        String token=DeviceCredentialService.decryptLanEnvelope(data.get("credentialEnvelope").getAsString());
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_TOKEN_SECRET,token);
        cachedDeviceToken = token;
        SecureCredentialStore.write(API_TOKEN_EXPIRES_SECRET,data.get("expiresAt").getAsString());
        resetTransport(false, false);
        return true;
    }

    /** Refreshes descriptive workstation details without changing approval or friendly-name policy. */
    public static synchronized void syncDeviceMetadata() throws Exception {
        if (!isPaired()) return;
        JsonObject request=new JsonObject();
        addDeviceMetadata(request,DeviceUtils.collectDeviceInfo());
        JsonObject response=post("/v1/devices/metadata",request,true,false);
        saveServerAssignedLocation(response.has("locationId")&&!response.get("locationId").isJsonNull()
                ? response.get("locationId").getAsInt() : null);
    }

    /** Keeps descriptive workstation details current without delaying readiness. */
    public static void syncDeviceMetadataWithoutWaiting() {
        if (!isPaired()) return;
        UiTaskRunner.supplyAsync(() -> {
            try { syncDeviceMetadata(); } catch (Exception ignored) { }
            return null;
        });
    }

    public static boolean isDeviceAutoLaunchEnabled() throws Exception {
        JsonObject result = post("/v1/devices/auto-launch", new JsonObject(), true, false);
        return result.has("enabled") && result.get("enabled").getAsBoolean();
    }

    private static void addDeviceMetadata(JsonObject request, DeviceInfo device) {
        request.addProperty("deviceName",device.getDeviceName());
        request.addProperty("hostname",device.getHostname());
        request.addProperty("osName",device.getOsName());
        request.addProperty("osVersion",device.getOsVersion());
        request.addProperty("osArch",device.getOsArch());
        request.addProperty("javaVersion",device.getJavaVersion());
        request.addProperty("appVersion",device.getAppVersion());
        request.addProperty("localUsername",device.getLocalUsername());
        request.addProperty("macAddresses",device.getMacAddresses());
    }

    /** Called silently at startup; pending approval never becomes an employee prompt. */
    public static synchronized boolean claimApprovedCredential() throws Exception {
        String challenge = SecureCredentialStore.read(DeviceCredentialService.LAN_API_PAIRING_CHALLENGE_SECRET);
        String fingerprint = SecureCredentialStore.read(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET);
        if (challenge == null || fingerprint == null) return false;
        DeviceInfo device = DeviceUtils.collectDeviceInfo();
        JsonObject request = new JsonObject();
        request.addProperty("installationId", device.getInstallationId());
        request.addProperty("publicKey", DeviceCredentialService.pairingPublicKey());
        request.addProperty("pairingChallenge", challenge);
        JsonObject data;
        try {
            data = post(studioClient()?"/v1/studio/devices/claim":"/v1/devices/claim", request, false, false);
        } catch (LanApiException ex) {
            if ("PAIRING_PENDING".equals(ex.code())) return false;
            throw ex;
        }
        String token = DeviceCredentialService.decryptLanEnvelope(
                data.get("credentialEnvelope").getAsString());
        saveServerAssignedLocation(data.has("locationId") ? data.get("locationId").getAsInt() : null);
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_TOKEN_SECRET, token);
        cachedDeviceToken = token;
        SecureCredentialStore.write(API_TOKEN_EXPIRES_SECRET, data.get("expiresAt").getAsString());
        SecureCredentialStore.delete(DeviceCredentialService.LAN_API_PAIRING_CHALLENGE_SECRET);
        clearTransferState();
        resetTransport(false, false);
        return true;
    }

    public static LoginResult loginWithSupabase(String accessToken, int locationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("supabaseAccessToken", accessToken);
        request.addProperty("locationId", locationId);
        JsonObject data = post("/v1/sessions/login", request, true, false);
        return saveSession(data);
    }

    public static LoginResult loginOffline(String identifier, char[] secret, int locationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("identifier", identifier);
        request.addProperty("secret", new String(secret));
        request.addProperty("locationId", locationId);
        try {
            return saveSession(post("/v1/sessions/login", request, true, false));
        } finally {
            java.util.Arrays.fill(secret, '\0');
        }
    }

    /**
     * Normal employee login. The server chooses Supabase Auth when reachable
     * and the server-held password/PIN verifier when internet is unavailable.
     */
    public static LoginResult loginWithCredentials(String identifier, char[] secret, int locationId) throws Exception {
        return loginOffline(identifier, secret, locationId);
    }

    public static LoginResult loginWithWallet(String credential,char[] pin,int locationId,String method)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("walletCredential",credential);request.addProperty("pin",new String(pin));request.addProperty("locationId",locationId);request.addProperty("presentationMethod",method);
        try{return saveSession(post("/v1/sessions/wallet-login",request,true,false));}finally{java.util.Arrays.fill(pin,'\0');}
    }

    public static List<RemoteStore> loadRemoteStores() throws Exception {
        JsonObject data = post("/v1/sessions/stores", new JsonObject(), true, true);
        RemoteStore[] stores = GSON.fromJson(data.getAsJsonArray("stores"), RemoteStore[].class);
        return stores == null ? List.of() : List.of(stores);
    }

    public static LoginResult switchRemoteStore(int locationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("locationId", locationId);
        return saveSession(post("/v1/sessions/switch-store", request, true, true));
    }

    public static List<RemoteCommand> loadRemoteCommands() throws Exception {
        JsonObject data = post("/v1/remote/commands", new JsonObject(), true, true);
        RemoteCommand[] commands = GSON.fromJson(data.getAsJsonArray("commands"), RemoteCommand[].class);
        return commands == null ? List.of() : List.of(commands);
    }

    public record BadgeTapResult(boolean pinRequired, boolean pinConfigured, LoginResult session) {}

    public static BadgeTapResult loginWithBadgeTap(String badgeId, int locationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("badgeId", badgeId);
        request.addProperty("locationId", locationId);
        request.addProperty("loginIfAllowed", true);
        JsonObject data = post("/v1/sessions/badge-status", request, true, false);
        return finishBadgeTap(data, () -> saveSession(data),
                () -> loginWithCredentials(badgeId, new char[0], locationId));
    }

    static BadgeTapResult finishBadgeTap(JsonObject data, java.util.concurrent.Callable<LoginResult> save,
                                         java.util.concurrent.Callable<LoginResult> legacyLogin) throws Exception {
        if (data.has("sessionToken")) return new BadgeTapResult(false, false, save.call());
        if (!data.has("pinRequired") || !data.has("pinConfigured")) {
            throw new IOException("The store server returned incomplete badge settings.");
        }
        boolean configured = data.get("pinConfigured").getAsBoolean();
        if (data.get("pinRequired").getAsBoolean()) return new BadgeTapResult(true, configured, null);
        // Older servers only return status and still require a separate login.
        return new BadgeTapResult(false, configured, legacyLogin.call());
    }

    public static BadgeStatus badgeStatus(String badgeId, int locationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("badgeId", badgeId);
        request.addProperty("locationId", locationId);
        return GSON.fromJson(post("/v1/sessions/badge-status", request, true, false), BadgeStatus.class);
    }

    public static boolean isBadgePinConfigured(String badgeId, int locationId) throws Exception {
        return badgeStatus(badgeId, locationId).pinConfigured();
    }

    public static LoginResult setupBadgePin(String badgeId, char[] accountPassword,
                                            char[] pin, int locationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("badgeId", badgeId);
        request.addProperty("accountPassword", new String(accountPassword));
        request.addProperty("pin", new String(pin));
        request.addProperty("locationId", locationId);
        try {
            return saveSession(post("/v1/sessions/badge-pin-setup", request, true, false));
        } finally {
            java.util.Arrays.fill(accountPassword, '\0');
            java.util.Arrays.fill(pin, '\0');
        }
    }

    public static JsonObject refreshSession() throws Exception {
        JsonObject data = post("/v1/sessions/refresh", new JsonObject(), true, true);
        if (data.has("sessionToken")) {
            saveEmployeeSession(data.get("sessionToken").getAsString(),
                    data.has("persistentLoginAllowed") && data.get("persistentLoginAllowed").getAsBoolean());
        }
        return data;
    }

    public static LoginResult refreshLoginSession() throws Exception {
        JsonObject data = post("/v1/sessions/refresh", new JsonObject(), true, true);
        if (data.has("sessionToken")) {
            saveEmployeeSession(data.get("sessionToken").getAsString(),
                    data.has("persistentLoginAllowed") && data.get("persistentLoginAllowed").getAsBoolean());
        }
        return GSON.fromJson(data, LoginResult.class);
    }

    public static SessionPolicy loadSessionPolicy() throws Exception {
        return GSON.fromJson(post("/v1/sessions/policy", new JsonObject(), true, true),
                SessionPolicy.class);
    }

    public static boolean hasEmployeeSession() {
        return employeeSession() != null;
    }

    public static void clearEmployeeSession() {
        SecureCredentialStore.delete(API_SESSION_SECRET);
        cachedEmployeeSession = null;
        SessionDataCache.clear();
    }

    public static ApprovalResult requestManagerApproval(String managerIdentifier, char[] password,
                                                        String permissionKey, String actionKey,
                                                        String resourceIdentity) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("managerIdentifier", managerIdentifier);
        request.addProperty("password", new String(password));
        request.addProperty("permissionKey", permissionKey);
        request.addProperty("actionKey", actionKey);
        request.addProperty("resourceHash", LanSecurity.sha256(resourceIdentity == null ? "" : resourceIdentity));
        try {
            JsonObject data = post("/v1/approvals", request, true, true);
            return GSON.fromJson(data, ApprovalResult.class);
        } finally {
            java.util.Arrays.fill(password, '\0');
        }
    }

    public static final String TV_MAIN = "Main screen";
    public static final String TV_CATALOG = "catalog";
    public record TvPlaylist(String id, String name, List<Integer> ids, long revision) {
        @Override public String toString() { return name; }
    }

    public static List<TvPlaylist> tvPlaylists() throws Exception {
        var data = post("/v1/tv/playlists", new JsonObject(), true, true);
        return List.of(GSON.fromJson(data.get("playlists"), TvPlaylist[].class));
    }

    public static TvPlaylist saveTvPlaylist(TvPlaylist playlist) throws Exception {
        return GSON.fromJson(post("/v1/tv/playlist", GSON.toJsonTree(playlist).getAsJsonObject(),
                true, true), TvPlaylist.class);
    }

    public static void deleteTvPlaylist(TvPlaylist playlist) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("id", playlist.id());
        body.addProperty("revision", playlist.revision());
        post("/v1/tv/remove-playlist", body, true, true);
    }

    public static List<TvAd> tvCatalogPreview(String format) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("format", format);
        return List.of(GSON.fromJson(post("/v1/tv/preview", body, true, true).get("ads"), TvAd[].class));
    }

    public record TvScreen(String id, String computer, String output, String label, List<Integer> ids,
                           int seconds, boolean enabled, long revision, boolean online, boolean local, TvNow now,
                           String playlistId, DeckersTvStyle style) {
        public TvScreen {
            if (style == null) style = DeckersTvStyle.DEFAULT;
        }
        public TvScreen(String id, String computer, String output, String label, List<Integer> ids,
                        int seconds, boolean enabled, long revision, boolean online, boolean local, TvNow now,
                        String playlistId) {
            this(id, computer, output, label, ids, seconds, enabled, revision, online, local, now, playlistId, null);
        }
        public TvScreen(String id, String computer, String output, String label, List<Integer> ids,
                        int seconds, boolean enabled, long revision, boolean online, boolean local, TvNow now) {
            this(id, computer, output, label, ids, seconds, enabled, revision, online, local, now, null);
        }
        public boolean main() { return TV_MAIN.equals(output); }
        @Override public String toString() {
            return (local ? "This PC  ·  " : "") + computer + "  ·  " + output
                    + (label.isBlank() ? "" : "  ·  " + label)
                    + (online ? "  ·  Online" : "  ·  Offline") + (enabled ? "  ·  Enabled" : "  ·  Stopped");
        }
    }
    public record TvSettings(String id, String label, List<Integer> ids, int seconds, boolean enabled,
                             long revision, boolean mainConfirmed, String playlistId, long playlistRevision,
                             DeckersTvStyle style) {
        public TvSettings(String id, String label, List<Integer> ids, int seconds, boolean enabled,
                          long revision, boolean mainConfirmed, String playlistId, long playlistRevision) {
            this(id, label, ids, seconds, enabled, revision, mainConfirmed, playlistId, playlistRevision, null);
        }
        public TvSettings(String id, String label, List<Integer> ids, int seconds, boolean enabled,
                          long revision, boolean mainConfirmed) {
            this(id, label, ids, seconds, enabled, revision, mainConfirmed, null, 0);
        }
        public TvSettings(String id, String label, List<Integer> ids, int seconds, boolean enabled, long revision) {
            this(id, label, ids, seconds, enabled, revision, false);
        }
    }
    public record TvAd(int productId, String name, String size, String color, String flavor,
                       BigDecimal price, String imageUrl, String artwork) {
        public TvAd(int productId, String name, String size, String color, String flavor,
                    BigDecimal price, String imageUrl) {
            this(productId, name, size, color, flavor, price, imageUrl, null);
        }
    }
    public enum TvState { PLAYING, IDLE, PAUSED, IDENTIFYING, WAITING }
    public record TvReport(TvState state, long revision, TvAd ad, boolean photo, int cue, int width, int height) {
        public TvReport(TvState state, long revision, TvAd ad, boolean photo) {
            this(state, revision, ad, photo, 0, 0, 0);
        }
    }
    public record TvNow(TvState state, long revision, TvAd ad, boolean photo, int position, int total,
                        int cue, int width, int height) {
        public TvNow(TvState state, long revision, TvAd ad, boolean photo, int position, int total) {
            this(state, revision, ad, photo, position, total, 0, 0, 0);
        }
        public double aspect() { return width > 0 && height > 0 ? width / (double)height : 16.0 / 9; }
    }

    public static List<TvScreen> tvScreens() throws Exception {
        JsonObject data = post("/v1/tv/screens", new JsonObject(), true, true);
        return List.of(GSON.fromJson(data.get("screens"), TvScreen[].class));
    }

    public static void saveTv(TvSettings settings) throws Exception {
        post("/v1/tv/configure", GSON.toJsonTree(settings).getAsJsonObject(), true, true);
    }

    public static void assignTvPlaylist(List<TvSettings> assignments) throws Exception {
        var body = new JsonObject();
        body.add("assignments", GSON.toJsonTree(assignments));
        post("/v1/tv/configure", body, true, true);
    }

    public record TvPlayback(int seconds, List<TvAd> ads, long revision, boolean enabled, DeckersTvStyle style) {
        public TvPlayback {
            ads = List.copyOf(ads);
            if (!ads.isEmpty()) enabled = true; // Also read older servers which only return ads.
            if (style == null) style = DeckersTvStyle.DEFAULT;
        }
        public TvPlayback(int seconds, List<TvAd> ads, long revision) { this(seconds, ads, revision, !ads.isEmpty(), null); }
        public TvPlayback(int seconds, List<TvAd> ads) { this(seconds, ads, 0); }
        String contentTag() { return LanSecurity.sha256(GSON.toJson(this)); }
    }

    public static TvPlayback tvPlayback(String output, TvReport report, String format) throws Exception {
        return tvPlayback(output, report, format, null);
    }

    public static TvPlayback tvPlayback(String output, TvReport report, String format, TvPlayback previous) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("output", output);
        request.add("report", GSON.toJsonTree(report));
        request.addProperty("format", format);
        if (previous != null && previous.ads().size() >= 10) request.addProperty("known", previous.contentTag());
        JsonObject data = post("/v1/tv/play", request, true, false);
        if (previous != null && data.has("unchanged") && data.get("unchanged").getAsBoolean()) return previous;
        return GSON.fromJson(data, TvPlayback.class);
    }

    public static byte[] tvImage(String output, String reference, String format) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("format", format);
        request.addProperty("output", output);
        request.addProperty("reference", reference);
        return java.util.Base64.getDecoder().decode(post("/v1/tv/image", request, true, false)
                .get("bytesBase64").getAsString());
    }

    public static List<CatalogProduct> searchCatalog(String query) throws Exception {
        return searchCatalog(query, null);
    }

    public static List<CatalogProduct> searchCatalog(String query, String productType) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("query", query == null ? "" : query);
        if (productType != null && !productType.isBlank()) {
            request.addProperty("productType", productType);
        }
        JsonObject data = post("/v1/catalog/search", request, true, true);
        CatalogProduct[] products = GSON.fromJson(data.getAsJsonArray("products"), CatalogProduct[].class);
        return products == null ? List.of() : List.of(products);
    }

    public static CatalogIdentifierLookup lookupCatalogIdentifier(String identifier) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("identifier", identifier == null ? "" : identifier);
        return GSON.fromJson(post("/v1/catalog/identifier", request, true, true), CatalogIdentifierLookup.class);
    }

    public static String generateCatalogBarcode() throws Exception {
        return post("/v1/catalog/barcodes/generate", new JsonObject(), true, true)
                .get("barcode").getAsString();
    }

    public static List<CustomerAccount> loadCustomerAccounts() throws Exception {
        return loadSaleAccounts().customers();
    }

    public static SaleAccounts loadSaleAccounts() throws Exception {
        JsonObject data = post("/v1/customers/accounts", new JsonObject(), true, true);
        CustomerAccount[] accounts = GSON.fromJson(data.getAsJsonArray("accounts"), CustomerAccount[].class);
        return new SaleAccounts(accounts == null ? List.of() : List.of(accounts),
                GSON.fromJson(data.get("expenseAccount"), StoreExpenseAccount.class));
    }

    public record SaleAccounts(List<CustomerAccount> customers, StoreExpenseAccount expenseAccount) {}
    public record StoreExpenseAccount(int storeId, String name) {}
    public record ExpenseCheckoutLine(int productId, int quantity) {}
    public record ExpenseCheckoutRequest(int storeId, String representativeName, String signaturePngBase64,
                                         List<ExpenseCheckoutLine> lines) {}
    public record ExpenseCheckoutResult(String checkoutId, String accountName, BigDecimal total) {}

    public static ExpenseCheckoutResult checkoutExpense(ExpenseCheckoutRequest request, String key) throws Exception {
        requireIdempotencyKey(key, "An expense checkout idempotency key is required.");
        return GSON.fromJson(stockLedger("checkout", GSON.toJsonTree(request).getAsJsonObject(), key),
                ExpenseCheckoutResult.class);
    }

    public static CashDrawerStatus currentCashDrawer() throws Exception {
        JsonObject data = post("/v1/cash-drawers/current", new JsonObject(), true, true);
        return GSON.fromJson(data, CashDrawerStatus.class);
    }

    public static SalesSettings loadSalesSettings() throws Exception {
        return GSON.fromJson(post("/v1/sales/settings", new JsonObject(), true, true), SalesSettings.class);
    }

    public static JsonObject customOrderHold(JsonObject request,String resumeKey)throws Exception {
        return resumeKey==null?post("/v1/custom-orders/holds",request,true,true):post("/v1/custom-orders/holds",request,true,true,Map.of("Idempotency-Key",resumeKey));
    }

    public static HeldCartCreated createHeldCart(HeldCartCreateRequest request, String idempotencyKey) throws Exception {
        return createHeldCart(request, idempotencyKey, null, null);
    }

    public static HeldCartCreated createHeldCart(HeldCartCreateRequest request, String idempotencyKey,
                                                  UUID overrideId, String draft) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Held-cart idempotency key is required.");
        return GSON.fromJson(post("/v1/held-carts/create", overrideBody(request, overrideId, draft),
                true, true, Map.of("Idempotency-Key", idempotencyKey)), HeldCartCreated.class);
    }

    public static List<HeldCartSummary> listHeldCarts() throws Exception {
        JsonObject data = post("/v1/held-carts/list", new JsonObject(), true, true);
        HeldCartSummary[] rows = GSON.fromJson(data.getAsJsonArray("heldCarts"), HeldCartSummary[].class);
        return rows == null ? List.of() : List.of(rows);
    }

    public static HeldCartPayload resumeHeldCart(int heldCartId, String idempotencyKey) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Held-cart resume idempotency key is required.");
        JsonObject request = new JsonObject(); request.addProperty("heldCartId", heldCartId);
        return GSON.fromJson(post("/v1/held-carts/resume", request, true, true,
                Map.of("Idempotency-Key", idempotencyKey)), HeldCartPayload.class);
    }

    public static List<SalesHistoryRow> loadSalesHistory(String search, String fromDate, String toDate) throws Exception {
        return loadSalesHistory(search,fromDate,toDate,null,false).transactions();
    }

    public static SalesHistoryResult loadSalesHistory(String search,String fromDate,String toDate,
                                                       Integer locationId,boolean allStores)throws Exception{
        JsonObject request = new JsonObject(); request.addProperty("search", search == null ? "" : search);
        request.addProperty("fromDate", fromDate == null ? "" : fromDate);
        request.addProperty("toDate", toDate == null ? "" : toDate);
        if(locationId!=null)request.addProperty("locationId",locationId);request.addProperty("allStores",allStores);
        JsonObject data = post("/v1/sales/history", request, true, true);
        SalesHistoryRow[] rows = GSON.fromJson(data.getAsJsonArray("transactions"), SalesHistoryRow[].class);
        CrossStoreStoreOption[]stores=GSON.fromJson(data.getAsJsonArray("stores"),CrossStoreStoreOption[].class);
        return new SalesHistoryResult(rows==null?List.of():List.of(rows),stores==null?List.of():List.of(stores),
                data.has("currentLocationId")?data.get("currentLocationId").getAsInt():0);
    }

    public static SaleHistoryDetails loadSaleHistoryDetails(int saleId) throws Exception {
        return loadSaleHistoryDetails(saleId,null);
    }
    public static SaleHistoryDetails loadSaleHistoryDetails(int saleId,Integer sourceLocationId)throws Exception{
        JsonObject request = new JsonObject(); request.addProperty("saleId", saleId);
        if(sourceLocationId!=null)request.addProperty("sourceLocationId",sourceLocationId);
        return GSON.fromJson(post("/v1/sales/details", request, true, true), SaleHistoryDetails.class);
    }

    public static InventoryLookups loadInventoryLookups(Integer categoryId) throws Exception {
        JsonObject request=new JsonObject(); if(categoryId!=null)request.addProperty("categoryId",categoryId);
        return GSON.fromJson(post("/v1/inventory/lookups",request,true,true),InventoryLookups.class);
    }

    public static List<LookupItem> searchReceivingItems(String query)throws Exception{
        return searchReceivingItems(query,false);
    }
    public static List<LookupItem> searchReceivingItems(String query,boolean scan)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("query",query==null?"":query);
        request.addProperty("scan",scan);
        JsonObject data=post("/v1/inventory/receiving-search",request,true,true);
        LookupItem[]rows=GSON.fromJson(data.getAsJsonArray("items"),LookupItem[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static ReceivingBarcodeResult addReceivingBarcode(ReceivingBarcodeRequest request,String idempotencyKey)throws Exception{
        requireIdempotencyKey(idempotencyKey,"A receiving barcode idempotency key is required.");
        return GSON.fromJson(post("/v1/inventory/receiving-barcode",GSON.toJsonTree(request).getAsJsonObject(),true,true,
                Map.of("Idempotency-Key",idempotencyKey)),ReceivingBarcodeResult.class);
    }

    public static JsonObject productTagsState() throws Exception {
        return post("/v1/products/tags/state",new JsonObject(),true,true);
    }
    public static JsonObject updateProductTags(JsonObject request,String key) throws Exception {
        return post("/v1/products/tags/update",request,true,true,Map.of("Idempotency-Key",key));
    }

    public static InventoryResult loadInventory(InventoryRequest request)throws Exception{
        return loadInventory(request,List.of());
    }
    public static InventoryResult loadInventory(InventoryRequest request,List<String> tagIds)throws Exception{
        loadProductGroups();JsonObject body=GSON.toJsonTree(request).getAsJsonObject();body.add("tagIds",GSON.toJsonTree(tagIds));
        return GSON.fromJson(post("/v1/inventory/list",body,true,true),InventoryResult.class);
    }

    public static void updateInventoryCell(InventoryCellUpdate request,String idempotencyKey)throws Exception{
        post("/v1/products/inline-update",GSON.toJsonTree(request).getAsJsonObject(),true,true,
                Map.of("Idempotency-Key",idempotencyKey));
    }

    public static CrossStoreInventoryResult loadCrossStoreInventory(String query,Integer locationId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("query",query==null?"":query);
        if(locationId!=null)request.addProperty("locationId",locationId);
        return GSON.fromJson(post("/v1/inventory/cross-store-search",request,true,true),CrossStoreInventoryResult.class);
    }

    public static InventoryDetails loadInventoryDetails(int productId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        return GSON.fromJson(post("/v1/inventory/details",request,true,true),InventoryDetails.class);
    }

    public static List<ReceivingHistoryRow> loadReceivingHistory(String search,String fromDate,String toDate)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("search",search==null?"":search);
        request.addProperty("fromDate",fromDate==null?"":fromDate);request.addProperty("toDate",toDate==null?"":toDate);
        JsonObject data=post("/v1/inventory/receiving-history",request,true,true);
        ReceivingHistoryRow[]rows=GSON.fromJson(data.getAsJsonArray("records"),ReceivingHistoryRow[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static JsonObject stockLedger(String action,JsonObject request,String key)throws Exception {
        return key==null?post("/v1/stock-ledger/"+action,request,true,true):post("/v1/stock-ledger/"+action,request,true,true,Map.of("Idempotency-Key",key));
    }

    public static ReceiveInventoryResult receiveInventory(ReceiveInventoryRequest request,String idempotencyKey)throws Exception{
        requireIdempotencyKey(idempotencyKey,"Inventory receiving idempotency key is required.");
        return GSON.fromJson(post("/v1/inventory/receive",GSON.toJsonTree(request).getAsJsonObject(),true,true,
                Map.of("Idempotency-Key",idempotencyKey)),ReceiveInventoryResult.class);
    }

    public static List<TransferLocation> loadTransferDestinations()throws Exception{
        JsonObject data=post("/v1/transfers/destinations",new JsonObject(),true,true);
        TransferLocation[]rows=GSON.fromJson(data.getAsJsonArray("locations"),TransferLocation[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static List<TransferProduct> searchTransferProducts(String query)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("query",query==null?"":query);
        JsonObject data=post("/v1/transfers/products",request,true,true);
        TransferProduct[]rows=GSON.fromJson(data.getAsJsonArray("products"),TransferProduct[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static List<IncomingTransfer> loadIncomingTransfers()throws Exception{
        JsonObject data=post("/v1/transfers/incoming",new JsonObject(),true,true);
        IncomingTransfer[]rows=GSON.fromJson(data.getAsJsonArray("transfers"),IncomingTransfer[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static List<OutgoingTransfer> loadOutgoingTransfers()throws Exception{
        JsonObject data=post("/v1/transfers/outgoing",new JsonObject(),true,true);
        OutgoingTransfer[]rows=GSON.fromJson(data.getAsJsonArray("transfers"),OutgoingTransfer[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static List<TransferDetailItem> loadTransferItems(long transferId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("transferId",transferId);
        JsonObject data=post("/v1/transfers/items",request,true,true);
        TransferDetailItem[]rows=GSON.fromJson(data.getAsJsonArray("items"),TransferDetailItem[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static CreateTransferResult createTransfer(CreateTransferRequest request,String idempotencyKey)throws Exception{
        requireIdempotencyKey(idempotencyKey,"Transfer idempotency key is required.");
        return GSON.fromJson(post("/v1/transfers/create",GSON.toJsonTree(request).getAsJsonObject(),true,true,
                Map.of("Idempotency-Key",idempotencyKey)),CreateTransferResult.class);
    }

    public static CreateTransferResult changeTransfer(long transferId,String action,CreateTransferRequest change,String key)throws Exception {
        return changeTransfer(transferId,action,change,null,key);
    }

    public static CreateTransferResult changeTransfer(long transferId,String action,CreateTransferRequest change,CreateTransferRequest expected,String key)throws Exception {
        requireIdempotencyKey(key,"Transfer change idempotency key is required.");
        JsonObject body=change==null?new JsonObject():GSON.toJsonTree(change).getAsJsonObject();
        body.addProperty("transferId",transferId);body.addProperty("action",action);
        if(expected!=null){body.add("expectedLines",GSON.toJsonTree(expected.lines()));body.addProperty("expectedNote",expected.note());}
        return GSON.fromJson(post("/v1/transfers/change",body,true,true,Map.of("Idempotency-Key",key)),CreateTransferResult.class);
    }

    public static ReceiveTransferResult receiveTransfer(long transferId,String idempotencyKey)throws Exception{
        return receiveTransfer(transferId,null,idempotencyKey);
    }

    public static ReceiveTransferResult receiveTransfer(long transferId,List<TransferLine> expected,String idempotencyKey)throws Exception {
        requireIdempotencyKey(idempotencyKey,"Transfer receiving idempotency key is required.");
        JsonObject request=new JsonObject();request.addProperty("transferId",transferId);
        if(expected!=null)request.add("expectedLines",GSON.toJsonTree(expected));
        return GSON.fromJson(post("/v1/transfers/receive",request,true,true,
                Map.of("Idempotency-Key",idempotencyKey)),ReceiveTransferResult.class);
    }

    public static DepartmentListResult loadDepartments(String search) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("search", search == null ? "" : search);
        return GSON.fromJson(post("/v1/catalog/departments/list", request, true, true), DepartmentListResult.class);
    }

    public static SavedDepartment saveDepartment(DepartmentSaveRequest request, String idempotencyKey) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Department idempotency key is required.");
        return GSON.fromJson(post("/v1/catalog/departments/save", GSON.toJsonTree(request).getAsJsonObject(),
                true, true, Map.of("Idempotency-Key", idempotencyKey)), SavedDepartment.class);
    }

    public static List<VendorRecord> loadVendors(String search) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("search", search == null ? "" : search);
        JsonObject data = post("/v1/catalog/vendors/list", request, true, true);
        VendorRecord[] rows = GSON.fromJson(data.getAsJsonArray("vendors"), VendorRecord[].class);
        return rows == null ? List.of() : List.of(rows);
    }

    public static SavedVendor saveVendor(VendorSaveRequest request, String idempotencyKey) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Vendor idempotency key is required.");
        return GSON.fromJson(post("/v1/catalog/vendors/save", GSON.toJsonTree(request).getAsJsonObject(),
                true, true, Map.of("Idempotency-Key", idempotencyKey)), SavedVendor.class);
    }

    public static List<CustomerTypeRecord> loadCustomerTypes(String search, boolean activeOnly) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("search", search == null ? "" : search);
        request.addProperty("activeOnly", activeOnly);
        JsonObject data = post("/v1/catalog/customer-types/list", request, true, true);
        CustomerTypeRecord[] rows = GSON.fromJson(data.getAsJsonArray("customerTypes"), CustomerTypeRecord[].class);
        return rows == null ? List.of() : List.of(rows);
    }

    public static SavedCustomerType saveCustomerType(CustomerTypeSaveRequest request,
                                                      String idempotencyKey) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Customer type idempotency key is required.");
        return GSON.fromJson(post("/v1/catalog/customer-types/save", GSON.toJsonTree(request).getAsJsonObject(),
                true, true, Map.of("Idempotency-Key", idempotencyKey)), SavedCustomerType.class);
    }

    public static List<EditableProduct> searchEditableProducts(String search) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("search", search == null ? "" : search);
        JsonObject data = post("/v1/products/edit-search", request, true, true);
        EditableProduct[] rows = GSON.fromJson(data.getAsJsonArray("products"), EditableProduct[].class);
        return rows == null ? List.of() : List.of(rows);
    }

    public static List<StudioProduct> studioProducts(long afterId) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("afterId",afterId);
        StudioProduct[] rows=GSON.fromJson(post("/v1/products/studio-list",request,true,true).getAsJsonArray("products"),StudioProduct[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static StudioSource studioSource(long productId) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        JsonObject data=post("/v1/products/studio-source",request,true,true);
        return new StudioSource(data.get("imageUrl").getAsString(),data.get("sha256").getAsString(),
                java.util.Base64.getDecoder().decode(data.get("bytesBase64").getAsString()));
    }

    public static StudioImportResult importStudioPhoto(long productId,String sourceImageUrl,String sourceSha256,byte[] jpeg) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("sourceImageUrl",sourceImageUrl);request.addProperty("sourceSha256",sourceSha256);
        request.addProperty("bytesBase64",java.util.Base64.getEncoder().encodeToString(jpeg));
        String key="studio-"+productId+"-"+sourceSha256.substring(0,16)+"-"+LanSecurity.sha256(java.util.Base64.getEncoder().encodeToString(jpeg)).substring(0,16);
        return GSON.fromJson(post("/v1/products/studio-import",request,true,true,Map.of("Idempotency-Key",key)),StudioImportResult.class);
    }

    public static List<StudioReview> studioReviews() throws Exception {
        StudioReview[] rows=GSON.fromJson(post("/v1/products/studio-reviews",new JsonObject(),true,true)
                .getAsJsonArray("reviews"),StudioReview[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static ImageCoverageSnapshot imageCoverage() throws Exception {
        JsonObject response=post("/v1/products/image-coverage",new JsonObject(),true,true);
        ImageCoverage[] images=GSON.fromJson(response.getAsJsonArray("images"),ImageCoverage[].class);
        StudioProduct[] products=GSON.fromJson(response.getAsJsonArray("products"),StudioProduct[].class);
        AdDraftSummary[] drafts=GSON.fromJson(response.getAsJsonArray("drafts"),AdDraftSummary[].class);
        return new ImageCoverageSnapshot(products==null?List.of():List.of(products),
                images==null?List.of():List.of(images),drafts==null?List.of():List.of(drafts));
    }

    public static void assignApprovedAdImage(long productId,String kind,String reference) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("kind",kind);request.addProperty("reference",reference);
        post("/v1/products/image-coverage-assign",request,true,true);
    }

    public static void approveAdDraft(long productId, String kind, byte[] png) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("kind",kind);
        request.addProperty("bytesBase64",java.util.Base64.getEncoder().encodeToString(png));
        post("/v1/products/image-coverage-assign",request,true,true);
    }

    public record AdDraft(String decision,long revision,String bytesBase64,String rejectionReason) {
        public AdDraft(String decision,long revision,String bytesBase64){this(decision,revision,bytesBase64,null);}
    }
    public record AdReviewItem(long productId,String name,String kind,String decision,long revision) {
        public String formatLabel() {
            return switch(kind) {
                case "ad_square" -> "Square (1:1)";
                case "ad_portrait" -> "Portrait (4:5)";
                case "ad_story" -> "Story (9:16)";
                case "ad_landscape" -> "Landscape (16:9)";
                default -> kind;
            };
        }
        @Override public String toString(){return productId+" · "+name+" · "+formatLabel();}
    }
    public record AdBatch(List<AdReviewItem> drafts,boolean waiting) {}
    public static AdBatch adBatch(String claim,boolean release) throws Exception {
        JsonObject request=new JsonObject();
        request.addProperty("action",release?"releaseBatch":"batch");
        request.addProperty("reviewClaim",claim);
        return GSON.fromJson(post("/v1/products/ad-draft",request,true,true),AdBatch.class);
    }
    public static List<AdReviewItem> adReviewQueue(String decision) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("action","list");request.addProperty("decision",decision);
        AdReviewItem[] rows=GSON.fromJson(post("/v1/products/ad-draft",request,true,true).getAsJsonArray("drafts"),AdReviewItem[].class);
        return rows==null?List.of():List.of(rows);
    }
    public static AdDraft adDraft(long productId,String kind,String action,long revision,byte[] png) throws Exception {
        return adDraft(productId,kind,action,revision,png,null,null);
    }
    public static AdDraft adDraft(long productId,String kind,String action,long revision,byte[] png,String rejectionReason,String claim) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("kind",kind);request.addProperty("action",action);request.addProperty("revision",revision);
        if(png!=null)request.addProperty("bytesBase64",java.util.Base64.getEncoder().encodeToString(png));
        if(rejectionReason!=null)request.addProperty("rejectionReason",rejectionReason);
        if(claim!=null)request.addProperty("reviewClaim",claim);
        return GSON.fromJson(post("/v1/products/ad-draft",request,true,true),AdDraft.class);
    }
    public static void approveSharedAdDraft(long productId,String kind,long revision,String claim) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("kind",kind);request.addProperty("draftRevision",revision);request.addProperty("reviewClaim",claim);
        post("/v1/products/image-coverage-assign",request,true,true);
    }

    public static byte[] studioReviewPhoto(long productId,String kind) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);request.addProperty("kind",kind);
        return java.util.Base64.getDecoder().decode(post("/v1/products/studio-review-photo",request,true,true)
                .get("bytesBase64").getAsString());
    }

    public static boolean uploadStudioReview(StudioReview review,byte[] original,byte[] preview) throws Exception {
        JsonObject request=GSON.toJsonTree(review).getAsJsonObject();
        request.addProperty("originalBase64",java.util.Base64.getEncoder().encodeToString(original));
        request.addProperty("previewBase64",java.util.Base64.getEncoder().encodeToString(preview));
        return post("/v1/products/studio-review-upload",request,true,true).get("created").getAsBoolean();
    }

    public static long decideStudioReview(long productId,long revision,String decision,String error) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("revision",revision);request.addProperty("decision",decision);
        request.addProperty("error",error==null?"":error);
        return post("/v1/products/studio-review-decision",request,true,true).get("revision").getAsLong();
    }

    public static long replaceRejectedStudioReview(long productId,long revision,String sourceSha256,byte[] jpeg) throws Exception {
        JsonObject request=new JsonObject();request.addProperty("productId",productId);
        request.addProperty("revision",revision);request.addProperty("sourceSha256",sourceSha256);
        request.addProperty("previewBase64",java.util.Base64.getEncoder().encodeToString(jpeg));
        return post("/v1/products/studio-review-replace",request,true,true).get("revision").getAsLong();
    }

    public record StudioProduct(long productId,String name,String imageUrl,List<String> additionalImageUrls) { }
    public record ImageCoverage(long productId,String kind,String reference,int width,int height) { }
    public record AdDraftSummary(long productId,String kind,String decision) { }
    public record ImageCoverageSnapshot(List<StudioProduct> products,List<ImageCoverage> images,List<AdDraftSummary> drafts) { }
    public record StudioSource(String imageUrl,String sha256,byte[] bytes) { }
    public record StudioImportResult(String status,String reference) { }
    public record StudioReview(long productId,String name,String imageUrl,String sha256,String decision,
                               String reference,String error,String generator,boolean generatedForReview,long revision) { }

    public static List<EditableProduct> searchArchivedProducts(String search)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("search",search==null?"":search);
        JsonObject data=post("/v1/products/archived-search",request,true,true);
        EditableProduct[] rows=GSON.fromJson(data.getAsJsonArray("products"),EditableProduct[].class);
        return rows==null?List.of():List.of(rows);
    }

    public static List<PriceTagCatalogItem> searchPriceTagItems(String search) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("search", search == null ? "" : search);
        JsonObject data = post("/v1/products/price-tags", request, true, true);
        PriceTagCatalogItem[] rows = GSON.fromJson(data.getAsJsonArray("items"), PriceTagCatalogItem[].class);
        return rows == null ? List.of() : List.of(rows);
    }

    public static PriceTagSettings loadPriceTagSettings() throws Exception {
        return GSON.fromJson(post("/v1/products/price-tag-settings", new JsonObject(), true, true),
                PriceTagSettings.class);
    }

    public static SavedProduct createProduct(ProductSaveRequest request, String idempotencyKey) throws Exception {
        return saveProduct("/v1/products/create", request, idempotencyKey);
    }

    public static SavedProduct updateProduct(ProductSaveRequest request, String idempotencyKey) throws Exception {
        return saveProduct("/v1/products/update", request, idempotencyKey);
    }

    public static ProductLifecycleResult archiveProduct(int productId,String reason,String key)throws Exception{return productLifecycle("/v1/products/archive",productId,reason,key);}
    public static ProductLifecycleResult restoreProduct(int productId,String reason,String key)throws Exception{return productLifecycle("/v1/products/restore",productId,reason,key);}
    private static ProductLifecycleResult productLifecycle(String path,int productId,String reason,String key)throws Exception{
        requireIdempotencyKey(key,"Product lifecycle idempotency key is required.");JsonObject request=new JsonObject();request.addProperty("productId",productId);request.addProperty("reason",reason==null?"":reason);
        return GSON.fromJson(post(path,request,true,true,Map.of("Idempotency-Key",key)),ProductLifecycleResult.class);
    }

    public static int archiveProducts(List<Integer> productIds,String reason,String key)throws Exception{
        return bulkProductAction("/v1/products/bulk-archive",productIds,reason,key);
    }

    public static int clearProductBarcodes(List<Integer> productIds,String key)throws Exception{
        return bulkProductAction("/v1/products/clear-barcodes",productIds,null,key);
    }

    private static int bulkProductAction(String path,List<Integer> productIds,String reason,String key)throws Exception{
        requireIdempotencyKey(key,"Product bulk-change idempotency key is required.");
        JsonObject request=new JsonObject();request.add("productIds",GSON.toJsonTree(productIds));
        if(reason!=null)request.addProperty("reason",reason);
        JsonObject result=post(path,request,true,true,Map.of("Idempotency-Key",key));
        return result.get("updatedCount").getAsInt();
    }

    public static List<NonRoundedPriceItem> loadNonRoundedProductPrices()throws Exception{
        JsonObject data=post("/v1/products/non-rounded-prices",new JsonObject(),true,true);
        NonRoundedPriceItem[] items=GSON.fromJson(data.getAsJsonArray("items"),NonRoundedPriceItem[].class);
        return items==null?List.of():List.of(items);
    }

    public static PriceRoundingResult updateRoundedProductPrices(List<PriceRoundingLine> lines,String idempotencyKey)throws Exception{
        requireIdempotencyKey(idempotencyKey,"Price-rounding idempotency key is required.");
        JsonObject request=new JsonObject();request.add("lines",GSON.toJsonTree(lines));
        return GSON.fromJson(post("/v1/products/round-prices",request,true,true,
                Map.of("Idempotency-Key",idempotencyKey)),PriceRoundingResult.class);
    }

    public static SyncStatusSnapshot loadSyncStatus() throws Exception {
        return GSON.fromJson(post("/v1/sync/status", new JsonObject(), true, true), SyncStatusSnapshot.class);
    }

    public static SyncStatusSnapshot runSyncNow() throws Exception {
        return GSON.fromJson(post("/v1/sync/run", new JsonObject(), true, true), SyncStatusSnapshot.class);
    }

    public static MobileItemWebStatus mobileItemWebStatus()throws Exception{return GSON.fromJson(post("/v1/mobile-item-web/status",new JsonObject(),true,true),MobileItemWebStatus.class);}
    public static MobileItemWebStatus startMobileItemWeb()throws Exception{return GSON.fromJson(post("/v1/mobile-item-web/start",new JsonObject(),true,true),MobileItemWebStatus.class);}
    public static MobileItemWebStatus stopMobileItemWeb()throws Exception{return GSON.fromJson(post("/v1/mobile-item-web/stop",new JsonObject(),true,true),MobileItemWebStatus.class);}
    public static MobileItemWebStatus renewMobileItemWebActivation()throws Exception{return GSON.fromJson(post("/v1/mobile-item-web/activation",new JsonObject(),true,true),MobileItemWebStatus.class);}
    public static MobileItemPhotoHandoff createMobileItemPhotoHandoff(String targetType,long targetId)throws Exception{JsonObject r=new JsonObject();r.addProperty("targetType",targetType);r.addProperty("targetId",targetId);return GSON.fromJson(post("/v1/mobile-item-web/photo-handoff",r,true,true),MobileItemPhotoHandoff.class);}
    public static MobileItemPhotoHandoffStatus mobileItemPhotoHandoffStatus(String handoffId)throws Exception{JsonObject r=new JsonObject();r.addProperty("handoffId",handoffId);return GSON.fromJson(post("/v1/mobile-item-web/photo-handoff/status",r,true,true),MobileItemPhotoHandoffStatus.class);}
    public static JsonObject employeeWebAdmin(String action, JsonObject request)throws Exception {
        JsonObject body=request==null?new JsonObject():request.deepCopy();
        body.addProperty("action",action);
        return post("/v1/employee-web/admin",body,true,true);
    }
    public static SchedulerWebStatus schedulerWebStatus()throws Exception{return GSON.fromJson(post("/v1/scheduler-web/status",new JsonObject(),true,true),SchedulerWebStatus.class);}
    public static SchedulerWebStatus startSchedulerWeb()throws Exception{return GSON.fromJson(post("/v1/scheduler-web/start",new JsonObject(),true,true),SchedulerWebStatus.class);}
    public static SchedulerWebStatus stopSchedulerWeb()throws Exception{return GSON.fromJson(post("/v1/scheduler-web/stop",new JsonObject(),true,true),SchedulerWebStatus.class);}

    public static void resolveSyncConflict(long conflictId) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("conflictId", conflictId);
        post("/v1/sync/resolve", request, true, true,
                Map.of("Idempotency-Key", UUID.randomUUID().toString()));
    }

    public static WorkstationSettings loadWorkstationSettings()throws Exception{
        return GSON.fromJson(post("/v1/workstation/settings",new JsonObject(),true,true),WorkstationSettings.class);
    }
    public static String updateWorkstationDeviceCode(String code)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("deviceCode",code);
        return post("/v1/workstation/device-code",request,true,true).get("deviceCode").getAsString();
    }
    public static String updateWorkstationTimezone(String timezone)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("timezone",timezone);
        return post("/v1/workstation/timezone",request,true,true).get("timezone").getAsString();
    }

    public static List<PhoneMinutesRecord> loadPhoneMinutes(Integer customerId,String search,int offset,String from,String to,String filterMethod)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("customerId",customerId);b.addProperty("search",search);b.addProperty("offset",offset);b.addProperty("from",from);b.addProperty("to",to);b.addProperty("filterMethod",filterMethod);
        PhoneMinutesRecord[] rows=GSON.fromJson(post("/v1/phone-minutes/history",b,true,true).getAsJsonArray("sales"),PhoneMinutesRecord[].class);return rows==null?List.of():List.of(rows);
    }
    public static void savePhoneMinutes(Integer customerId,String phone,BigDecimal amount,String method,String key)throws Exception {
        requireIdempotencyKey(key,"Minutes idempotency key is required.");JsonObject b=new JsonObject();b.addProperty("customerId",customerId);b.addProperty("phone",phone);b.addProperty("amount",amount);b.addProperty("method",method);
        post("/v1/phone-minutes/create",b,true,true,Map.of("Idempotency-Key",key));
    }
    public static void reversePhoneMinutes(long id,String reason,String key)throws Exception {
        requireIdempotencyKey(key,"Minutes idempotency key is required.");JsonObject b=new JsonObject();b.addProperty("minutesId",id);b.addProperty("reason",reason);
        post("/v1/phone-minutes/reverse",b,true,true,Map.of("Idempotency-Key",key));
    }
    public record PhoneMinutesRecord(long minutesId,String reference,String customerName,String phone,BigDecimal amount,BigDecimal paid,BigDecimal balanceDue,String method,long createdAtEpochMillis,String userName,String storeName,boolean reversed,String reversalReason,BigDecimal creditRemaining) { }
    public static List<CustomerAccountRecord> loadCustomerAccountRecords()throws Exception{
        JsonObject data=post("/v1/customer-accounts/list",new JsonObject(),true,true);
        CustomerAccountRecord[] rows=GSON.fromJson(data.getAsJsonArray("accounts"),CustomerAccountRecord[].class);
        return rows==null?List.of():List.of(rows);
    }
    public static JsonObject customerFiles(JsonObject request)throws Exception {
        return post("/v1/customer-accounts/files",request,true,true);
    }
    public static CustomerAccountRecord loadCustomerAccountDetails(int customerId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);
        return GSON.fromJson(post("/v1/customer-accounts/details",request,true,true),CustomerAccountRecord.class);
    }
    public static void auditCustomerCardOutput(int customerId,int templateSlot,String action)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);request.addProperty("templateSlot",templateSlot);request.addProperty("action",action);
        post("/v1/customer-accounts/card-audit",request,true,true);
    }
    public static CustomerCardDates issueCustomerCard(int customerId,java.time.LocalDate expiresOn,boolean renewal)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);request.addProperty("expiresOn",expiresOn.toString());request.addProperty("renewal",renewal);
        return GSON.fromJson(post("/v1/customer-accounts/card-issue",request,true,true),CustomerCardDates.class);
    }
    public static boolean setCustomerCreditHold(int customerId, boolean held, String key) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("customerId", customerId);
        request.addProperty("creditOnHold", held);
        return post("/v1/customer-accounts/credit-hold", request, true, true,
                Map.of("Idempotency-Key", key)).get("creditOnHold").getAsBoolean();
    }

    public static SavedCustomerAccount saveCustomerAccount(CustomerAccountSaveRequest request,String key)throws Exception{
        requireIdempotencyKey(key,"Customer account idempotency key is required.");
        return GSON.fromJson(post("/v1/customer-accounts/save",GSON.toJsonTree(request).getAsJsonObject(),true,true,
                Map.of("Idempotency-Key",key)),SavedCustomerAccount.class);
    }
    public static CustomerAccountMergeService.Preview previewCustomerAccountMerges()throws Exception {
        JsonObject request=new JsonObject();request.addProperty("action","PREVIEW");
        return GSON.fromJson(post("/v1/customer-accounts/merge",request,true,true),CustomerAccountMergeService.Preview.class);
    }
    public static CustomerAccountMergeService.Result mergeCustomerAccounts(String fingerprint,String key)throws Exception {
        requireIdempotencyKey(key,"Customer merge idempotency key is required.");
        JsonObject request=new JsonObject();request.addProperty("action","MERGE");request.addProperty("fingerprint",fingerprint);
        return GSON.fromJson(post("/v1/customer-accounts/merge",request,true,true,Map.of("Idempotency-Key",key)),CustomerAccountMergeService.Result.class);
    }
    public static CustomerAccountAdjustmentResult adjustCustomerAccount(CustomerAccountAdjustmentRequest request,String key)throws Exception{
        requireIdempotencyKey(key,"Customer account adjustment idempotency key is required.");
        return GSON.fromJson(post("/v1/customer-accounts/adjust",GSON.toJsonTree(request).getAsJsonObject(),true,true,
                Map.of("Idempotency-Key",key)),CustomerAccountAdjustmentResult.class);
    }
    public static CustomerTransactionResult loadCustomerTransactions(int customerId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);
        return GSON.fromJson(post("/v1/customer-accounts/transactions",request,true,true),CustomerTransactionResult.class);
    }
    public static CustomerPaymentResult loadCustomerPayments(int customerId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);
        return GSON.fromJson(post("/v1/customer-accounts/payments",request,true,true),CustomerPaymentResult.class);
    }
    public static List<CustomerOpenBalance> loadCustomerOpenBalances(int customerId)throws Exception{
        return loadCustomerOpenBalances(customerId,false);
    }
    public static List<CustomerOpenBalance> loadCustomerOpenBalances(int customerId,boolean includeItems)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);
        if(includeItems)request.addProperty("includeItems",true);
        JsonObject data=post("/v1/customer-accounts/open-balances",request,true,true);
        CustomerOpenBalance[] rows=GSON.fromJson(data.getAsJsonArray("balances"),CustomerOpenBalance[].class);
        return rows==null?List.of():List.of(rows);
    }
    public static AccountPaymentReceiptPayload loadAccountPaymentReceipt(int customerId,long transactionId)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("customerId",customerId);request.addProperty("transactionId",transactionId);
        return GSON.fromJson(post("/v1/customer-accounts/payment-receipt",request,true,true),AccountPaymentReceiptPayload.class);
    }
    public static void changeEmployeePin(char[]pin)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("pin",new String(pin));post("/v1/employees/change-pin",request,true,true);
    }
    public static ChangeBasketState loadChangeBasketState()throws Exception{return GSON.fromJson(post("/v1/cash/change-basket/state",new JsonObject(),true,true),ChangeBasketState.class);}
    public static long updateChangeBasket(Map<Integer,Integer>counts,String key)throws Exception{requireIdempotencyKey(key,"Change basket idempotency key is required.");
        JsonObject request=new JsonObject();request.add("denominationCounts",GSON.toJsonTree(counts));request.addProperty("notes","");
        return post("/v1/cash/change-basket/update",request,true,true,Map.of("Idempotency-Key",key)).get("updateId").getAsLong();}
    public static CashDrawerRegisterState loadCashDrawerRegisterState()throws Exception{return GSON.fromJson(post("/v1/cash/drawer/state",new JsonObject(),true,true),CashDrawerRegisterState.class);}
    public static CashDrawerSession openCashDrawer(String key)throws Exception{return cashDrawerSessionMutation("/v1/cash/drawer/open",new JsonObject(),key);}
    public static CashDrawerHandover handoverCashDrawer(long sessionId,BigDecimal count,String notes,String key)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);r.addProperty("countedCash",count);r.addProperty("notes",notes);
        return GSON.fromJson(post("/v1/cash/drawer/handover",r,true,true,Map.of("Idempotency-Key",key)).get("handover"),CashDrawerHandover.class);}
    public static CashDrawerHandover handoverCashDrawer(long sessionId,BigDecimal count,String notes,Map<String,Integer>denominations,Map<String,Integer>floats,BigDecimal floatTotal,BigDecimal cashInHand,String key)throws Exception{
        return handoverCashDrawer(sessionId,count,notes,denominations,floats,floatTotal,cashInHand,key,false);
    }
    public static CashDrawerHandover handoverCashDrawer(long sessionId,BigDecimal count,String notes,Map<String,Integer>denominations,Map<String,Integer>floats,BigDecimal floatTotal,BigDecimal cashInHand,String key,boolean acceptTakeover)throws Exception{
        return handoverCashDrawer(sessionId,count,notes,denominations,floats,floatTotal,cashInHand,key,acceptTakeover,false,null);
    }
    public static CashDrawerHandover handoverCashDrawer(long sessionId,BigDecimal count,String notes,Map<String,Integer>denominations,Map<String,Integer>floats,BigDecimal floatTotal,BigDecimal cashInHand,String key,boolean acceptTakeover,boolean takeoverWithoutHandover,Integer previousCashierUserId)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);r.addProperty("countedCash",count);r.addProperty("notes",notes);r.add("denominationCounts",GSON.toJsonTree(denominations));r.add("floatCounts",GSON.toJsonTree(floats));r.addProperty("floatTotal",floatTotal);r.addProperty("cashInHand",cashInHand);r.addProperty("complete",true);
        r.addProperty("acceptTakeover",acceptTakeover);
        r.addProperty("takeoverWithoutHandover",takeoverWithoutHandover);
        r.addProperty("previousCashierUserId",previousCashierUserId);
        return GSON.fromJson(post("/v1/cash/drawer/handover",r,true,true,Map.of("Idempotency-Key",key)).get("handover"),CashDrawerHandover.class);}
    public static CashDrawerCloseResult closeCashDrawer(long sessionId,BigDecimal count,String notes,String key)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);r.addProperty("countedCash",count);r.addProperty("notes",notes);
        return GSON.fromJson(post("/v1/cash/drawer/close",r,true,true,Map.of("Idempotency-Key",key)),CashDrawerCloseResult.class);}
    public static CashDrawerCloseResult closeCashDrawer(long sessionId,BigDecimal count,String notes,Map<String,Integer>denominations,Map<String,Integer>floats,BigDecimal floatTotal,BigDecimal cashInHand,String key)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);r.addProperty("countedCash",count);r.addProperty("notes",notes);r.add("denominationCounts",GSON.toJsonTree(denominations));r.add("floatCounts",GSON.toJsonTree(floats));r.addProperty("floatTotal",floatTotal);r.addProperty("cashInHand",cashInHand);r.addProperty("complete",true);
        return GSON.fromJson(post("/v1/cash/drawer/close",r,true,true,Map.of("Idempotency-Key",key)),CashDrawerCloseResult.class);}
    public static CashDrawerCloseResult closeCashDrawer(long sessionId,BigDecimal count,String notes,Map<String,Integer>denominations,Map<String,Integer>floats,BigDecimal floatTotal,BigDecimal cashInHand,BigDecimal overseasCounted,String overseasReason,String key)throws Exception{
        return closeCashDrawer(sessionId,count,notes,denominations,floats,floatTotal,cashInHand,overseasCounted,overseasReason,null,key);
    }
    public static CashDrawerCloseResult closeCashDrawer(long sessionId,BigDecimal count,String notes,Map<String,Integer>denominations,Map<String,Integer>floats,BigDecimal floatTotal,BigDecimal cashInHand,BigDecimal overseasCounted,String overseasReason,Map<String,Integer> overseasNotes,String key)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);r.addProperty("countedCash",count);r.addProperty("notes",notes);r.add("denominationCounts",GSON.toJsonTree(denominations));r.add("floatCounts",GSON.toJsonTree(floats));r.addProperty("floatTotal",floatTotal);r.addProperty("cashInHand",cashInHand);r.addProperty("complete",true);r.addProperty("overseasCounted",overseasCounted);r.addProperty("overseasReason",overseasReason);
        if (overseasNotes != null) r.add("overseasDenominationCounts", GSON.toJsonTree(overseasNotes));
        return GSON.fromJson(post("/v1/cash/drawer/close",r,true,true,Map.of("Idempotency-Key",key)),CashDrawerCloseResult.class);}
    public static List<CashDrawerSession> loadRecentCashDrawers()throws Exception{JsonObject d=post("/v1/cash/drawer/recent",new JsonObject(),true,true);
        CashDrawerSession[] rows=GSON.fromJson(d.getAsJsonArray("sessions"),CashDrawerSession[].class);return rows==null?List.of():List.of(rows);}
    public static CashDrawerSession reviseCashDrawer(long sessionId,BigDecimal count,String notes,String key)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);r.addProperty("countedCash",count);r.addProperty("notes",notes);return cashDrawerSessionMutation("/v1/cash/drawer/revise",r,key);}
    public static DrawerCountDraft loadCashDrawerDraft(long sessionId)throws Exception{JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);JsonObject d=post("/v1/cash/drawer/draft/load",r,true,true);return d.has("draft")&&!d.get("draft").isJsonNull()?GSON.fromJson(d.get("draft"),DrawerCountDraft.class):null;}
    public static DrawerCountDraft saveCashDrawerDraft(DrawerDraftRequest draft,String key)throws Exception{requireIdempotencyKey(key,"Drawer draft idempotency key is required.");JsonObject d=post("/v1/cash/drawer/draft/save",GSON.toJsonTree(draft).getAsJsonObject(),true,true,Map.of("Idempotency-Key",key));return GSON.fromJson(d.get("draft"),DrawerCountDraft.class);}
    public static List<DrawerCountEvent> loadCashDrawerHistory(long sessionId)throws Exception{JsonObject r=new JsonObject();r.addProperty("sessionId",sessionId);JsonObject d=post("/v1/cash/drawer/history",r,true,true);DrawerCountEvent[] rows=GSON.fromJson(d.getAsJsonArray("events"),DrawerCountEvent[].class);return rows==null?List.of():List.of(rows);}
    public static CashDrawerAdminState loadCashDrawerAdminState(Integer locationId,boolean includeInactive)throws Exception{JsonObject r=new JsonObject();
        if(locationId!=null)r.addProperty("locationId",locationId);r.addProperty("includeInactive",includeInactive);return GSON.fromJson(post("/v1/cash/drawer/admin-state",r,true,true),CashDrawerAdminState.class);}
    public static long saveCashDrawer(CashDrawerSaveRequest request,String key)throws Exception{return post("/v1/cash/drawer/save",GSON.toJsonTree(request).getAsJsonObject(),true,true,Map.of("Idempotency-Key",key)).get("drawerId").getAsLong();}
    public static void assignCashDrawer(long drawerId,int locationId,String deviceId,String notes,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("drawerId",drawerId);r.addProperty("locationId",locationId);r.addProperty("deviceId",deviceId);r.addProperty("notes",notes);post("/v1/cash/drawer/assign",r,true,true,Map.of("Idempotency-Key",key));}
    public static void unassignCashDrawer(long assignmentId,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("assignmentId",assignmentId);post("/v1/cash/drawer/unassign",r,true,true,Map.of("Idempotency-Key",key));}
    public static BigDecimal saveCashDrawerChangeTarget(int locationId,BigDecimal target,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("locationId",locationId);r.addProperty("targetAmount",target);return post("/v1/cash/drawer/change-target",r,true,true,Map.of("Idempotency-Key",key)).get("targetAmount").getAsBigDecimal();}
    private static CashDrawerSession cashDrawerSessionMutation(String path,JsonObject request,String key)throws Exception{return GSON.fromJson(post(path,request,true,true,Map.of("Idempotency-Key",key)).get("session"),CashDrawerSession.class);}
    public record MobileWebApp(String key,String name,String group,String gateway,String path) { }
    public record MobileManagedDevice(String deviceId,String name,String createdAt,String lastSeenAt,boolean revoked,long revision,List<String> apps,boolean rememberLogin,Map<String,Object> deviceInfo,String deviceInfoUpdatedAt) {
        public MobileManagedDevice(String deviceId,String name,String createdAt,String lastSeenAt,boolean revoked,long revision,List<String> apps,boolean rememberLogin){this(deviceId,name,createdAt,lastSeenAt,revoked,revision,apps,rememberLogin,Map.of(),"");}
        public MobileManagedDevice(String deviceId,String name,String createdAt,String lastSeenAt,boolean revoked,long revision,List<String> apps){this(deviceId,name,createdAt,lastSeenAt,revoked,revision,apps,false,Map.of(),"");}
    }
    public record MobileManagementState(List<MobileManagedDevice> devices,List<MobileWebApp> apps,String pairingUrl) { }
    public record MobilePairing(String url,String expiresAt) { }
    public static MobileManagementState loadMobileManagement()throws Exception {
        return GSON.fromJson(post("/v1/security/mobile-devices/state",new JsonObject(),true,true),MobileManagementState.class);
    }
    public static MobilePairing issueMobilePairing(String name,java.util.Set<String> apps,String key)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("name",name);b.add("apps",GSON.toJsonTree(apps));
        return GSON.fromJson(post("/v1/security/mobile-devices/issue",b,true,true,Map.of("Idempotency-Key",key)),MobilePairing.class);
    }
    public static void restoreMobileDevice(String deviceId,long revision,String key)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("deviceId",deviceId);body.addProperty("revision",revision);
        post("/v1/security/mobile-devices/restore",body,true,true,Map.of("Idempotency-Key",key));
    }
    public static MobilePairing issueMobileRepair(String deviceId,String key)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("deviceId",deviceId);
        return GSON.fromJson(post("/v1/security/mobile-devices/repair",b,true,true,Map.of("Idempotency-Key",key)),MobilePairing.class);
    }
    public static void saveMobileDevice(String id,long revision,String name,java.util.Set<String> apps,boolean revoke,String key)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("deviceId",id);b.addProperty("revision",revision);b.addProperty("name",name);b.addProperty("revoke",revoke);b.add("apps",GSON.toJsonTree(apps));
        post("/v1/security/mobile-devices/update",b,true,true,Map.of("Idempotency-Key",key));
    }
    public static void saveMobileDevice(String id,long revision,String name,java.util.Set<String> apps,boolean revoke,boolean rememberLogin,String key)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("deviceId",id);b.addProperty("revision",revision);b.addProperty("name",name);b.addProperty("revoke",revoke);b.addProperty("rememberLogin",rememberLogin);b.add("apps",GSON.toJsonTree(apps));
        post("/v1/security/mobile-devices/update",b,true,true,Map.of("Idempotency-Key",key));
    }
    public static List<ManagedDevice> loadManagedDevices()throws Exception{JsonObject d=post("/v1/security/devices/list",new JsonObject(),true,true);ManagedDevice[]a=GSON.fromJson(d.getAsJsonArray("devices"),ManagedDevice[].class);return a==null?List.of():List.of(a);}
    public static LanSupportClient.State loadLanSupportState() throws Exception {
        JsonObject data=post("/v1/security/devices/list",new JsonObject(),true,true);
        return GSON.fromJson(data,LanSupportClient.State.class);
    }
    static JsonObject syncLanSupport(String machineId) throws Exception {
        JsonObject body=new JsonObject();
        body.addProperty("machineId",machineId);
        return post("/v1/devices/lan-support",body,true,false);
    }
    public static void updateLanSupport(JsonObject body) throws Exception {
        post("/v1/security/devices/update",body,true,true,Map.of("Idempotency-Key",UUID.randomUUID().toString()));
    }
    static String lanSupportFingerprint() throws Exception {
        return SecureCredentialStore.read(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET);
    }
    static int lanSupportPort() throws Exception { return baseUri().getPort(); }
    public static RegisterTransfer prepareRegisterTransfer(int destinationLocationId,String reason,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("destinationLocationId",destinationLocationId);r.addProperty("reason",reason);JsonObject d=post("/v1/devices/transfers/prepare",r,true,true,Map.of("Idempotency-Key",key));RegisterTransfer transfer=GSON.fromJson(d,RegisterTransfer.class);enterTransferPending(transfer);return transfer;}
    public static RegisterTransfer inspectRegisterTransfer()throws Exception{return GSON.fromJson(post("/v1/devices/transfers/inspect",new JsonObject(),true,true),RegisterTransfer.class);}
    public static List<LocationRecord> loadRegisterTransferDestinations()throws Exception{JsonObject d=post("/v1/devices/transfers/destinations",new JsonObject(),true,true);LocationRecord[]a=GSON.fromJson(d.getAsJsonArray("locations"),LocationRecord[].class);return a==null?List.of():List.of(a);}
    public static RegisterTransfer cancelRegisterTransfer(String transferId,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("transferId",transferId);return GSON.fromJson(post("/v1/devices/transfers/cancel",r,true,true,Map.of("Idempotency-Key",key)),RegisterTransfer.class);}
    public static RegisterTransfer transferState(){try{String value=SecureCredentialStore.read(TRANSFER_STATE_SECRET);return value==null?null:GSON.fromJson(value,RegisterTransfer.class);}catch(Exception ex){return null;}}
    public static boolean isTransferPending(){RegisterTransfer state=transferState();return state!=null&&"PREPARED".equals(state.status());}
    public static void beginEmergencyRecovery(String reason)throws Exception{if(reason==null||reason.isBlank())throw new IllegalArgumentException("An emergency recovery reason is required.");RegisterTransfer state=new RegisterTransfer(null,null,null,0,"","Emergency destination","PREPARED",true,reason,null,null);SecureCredentialStore.write(TRANSFER_STATE_SECRET,GSON.toJson(state));clearServerTrust();}
    private static void enterTransferPending(RegisterTransfer transfer)throws Exception{SecureCredentialStore.write(TRANSFER_STATE_SECRET,GSON.toJson(transfer));clearServerTrust();}
    private static synchronized void clearServerTrust() throws Exception {
        try {
            deleteAndVerify(API_SESSION_SECRET);
            deleteAndVerify(DeviceCredentialService.LAN_API_TOKEN_SECRET);
            deleteAndVerify(API_TOKEN_EXPIRES_SECRET);
            deleteAndVerify(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET);
            deleteAndVerify(DeviceCredentialService.LAN_API_PAIRING_CHALLENGE_SECRET);
            deleteAndVerify(API_HOST_SECRET);
            deleteAndVerify(API_PORT_SECRET);
        } finally {
            resetTransport(true, true);
        }
    }
    private static void deleteAndVerify(String key)throws Exception{SecureCredentialStore.delete(key);if(SecureCredentialStore.read(key)!=null)throw new IOException("Could not clear old SmartStock server trust from "+SecureCredentialStore.backendLabel()+".");}
    private static void clearTransferState()throws Exception{RegisterTransfer state=transferState();SecureCredentialStore.delete(TRANSFER_STATE_SECRET);if(SecureCredentialStore.read(TRANSFER_STATE_SECRET)!=null&&state!=null)SecureCredentialStore.write(TRANSFER_STATE_SECRET,GSON.toJson(new RegisterTransfer(state.transferId(),state.deviceId(),state.sourceLocationId(),state.destinationLocationId(),state.sourceStoreName(),state.destinationStoreName(),"COMPLETED",state.emergency(),state.reason(),state.preparedAt(),state.expiresAt())));}
    public static List<DeviceSessionRecord> loadDeviceSessions(String deviceId)throws Exception{JsonObject r=new JsonObject();r.addProperty("deviceId",deviceId);JsonObject d=post("/v1/security/devices/sessions",r,true,true);DeviceSessionRecord[]a=GSON.fromJson(d.getAsJsonArray("sessions"),DeviceSessionRecord[].class);return a==null?List.of():List.of(a);}
    public static void updateManagedDevice(DeviceAdminUpdate request,String key)throws Exception{post("/v1/security/devices/update",GSON.toJsonTree(request).getAsJsonObject(),true,true,Map.of("Idempotency-Key",key));}
    public static List<SchedulerBrowserDevice> loadSchedulerBrowserDevices()throws Exception{JsonObject d=post("/v1/security/scheduler-devices/list",new JsonObject(),true,true);SchedulerBrowserDevice[]a=GSON.fromJson(d.getAsJsonArray("devices"),SchedulerBrowserDevice[].class);return a==null?List.of():List.of(a);}
    public static void updateSchedulerBrowserDevice(String deviceId,boolean staySignedIn,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("deviceId",deviceId);r.addProperty("staySignedIn",staySignedIn);post("/v1/security/scheduler-devices/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static ServerAdminState loadServerAdminState()throws Exception{
        JsonObject d=post("/v1/security/servers/list",new JsonObject(),true,true);
        ServerRecord[]a=GSON.fromJson(d.getAsJsonArray("servers"),ServerRecord[].class);
        ServerEvent[]events=GSON.fromJson(d.getAsJsonArray("events"),ServerEvent[].class);
        return new ServerAdminState(a==null?List.of():List.of(a),events==null?List.of():List.of(events),optionalString(d,"currentServerInstanceId"),optionalString(d,"localRole"));
    }
    public static JsonObject updateManagedServer(ServerAdminUpdate request,String key)throws Exception{
        return post("/v1/security/servers/update",GSON.toJsonTree(request).getAsJsonObject(),true,true,Map.of("Idempotency-Key",key));
    }
    public static JsonObject prepareStandby(String serverInstanceId,String key)throws Exception{return serverLifecycle("/v1/security/servers/prepare-standby",serverInstanceId,null,false,key);}
    public static JsonObject beginServerHandoff(String sourceId,String targetId,String key)throws Exception{return serverLifecycle("/v1/security/servers/begin-handoff",sourceId,targetId,false,key);}
    public static JsonObject loadServerHandoffStatus(String serverInstanceId,String handoffId)throws Exception{JsonObject r=new JsonObject();if(serverInstanceId!=null)r.addProperty("serverInstanceId",serverInstanceId);if(handoffId!=null)r.addProperty("handoffId",handoffId);return post("/v1/security/servers/handoff-status",r,true,true);}
    public static JsonObject emergencyServerTakeover(String standbyId,String key)throws Exception{return serverLifecycle("/v1/security/servers/emergency-takeover",standbyId,null,true,key);}
    public static JsonObject retireServer(String serverInstanceId,String key)throws Exception{return serverLifecycle("/v1/security/servers/retire",serverInstanceId,null,false,key);}
    private static JsonObject serverLifecycle(String path,String serverId,String targetId,boolean warning,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("serverInstanceId",serverId);if(targetId!=null)r.addProperty("targetServerInstanceId",targetId);r.addProperty("idempotencyKey",key);r.addProperty("warningAcknowledged",warning);return post(path,r,true,true,Map.of("Idempotency-Key",key));}
    public static DeviceSecurityStatus loadDeviceSecurityStatus()throws Exception{return GSON.fromJson(post("/v1/security/status",new JsonObject(),true,true),DeviceSecurityStatus.class);}
    public static List<LocationRecord> loadLocationRecords(String search)throws Exception{JsonObject r=new JsonObject();r.addProperty("search",search);JsonObject d=post("/v1/locations/list",r,true,true);LocationRecord[]a=GSON.fromJson(d.getAsJsonArray("locations"),LocationRecord[].class);return a==null?List.of():List.of(a);}
    public static StoreKeys.Dashboard loadStoreKeys(int locationId)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("locationId",locationId);
        return GSON.fromJson(post("/v1/store-keys/list",b,true,true),StoreKeys.Dashboard.class);
    }
    public static StoreKeys.Stores loadStoreKeyLocations() throws Exception {
        return GSON.fromJson(post("/v1/store-keys/stores", new JsonObject(), true, true), StoreKeys.Stores.class);
    }
    public static java.util.UUID resolveStoreKey(int locationId,String token)throws Exception {
        JsonObject b=new JsonObject();b.addProperty("locationId",locationId);b.addProperty("cardToken",token);
        return java.util.UUID.fromString(post("/v1/store-keys/resolve",b,true,true).get("keyId").getAsString());
    }
    public static void changeStoreKey(String action,JsonObject request,String requestId)throws Exception {
        post("/v1/store-keys/"+action,request,true,true,Map.of("Idempotency-Key",requestId));
    }
    public static StoreKeys.History loadStoreKeyHistory(JsonObject request)throws Exception {
        return GSON.fromJson(post("/v1/store-keys/history",request,true,true),StoreKeys.History.class);
    }
    public static int saveLocationRecord(LocationRecord r,String key)throws Exception{return post("/v1/locations/save",GSON.toJsonTree(r).getAsJsonObject(),true,true,Map.of("Idempotency-Key",key)).get("locationId").getAsInt();}
    public static EmailProcessingResult processLocationEmailOutbox()throws Exception{return GSON.fromJson(post("/v1/locations/process-email",new JsonObject(),true,true),EmailProcessingResult.class);}
    public static GmailClientStatus loadGmailClientStatus()throws Exception{return GSON.fromJson(post("/v1/locations/gmail/client-status",new JsonObject(),true,true),GmailClientStatus.class);}
    public static GmailClientStatus importGmailClient(String clientJson)throws Exception{JsonObject r=new JsonObject();r.addProperty("clientJson",clientJson);return GSON.fromJson(post("/v1/locations/gmail/import-client",r,true,true),GmailClientStatus.class);}
    public static GmailConnectionStatus loadGmailStatus(String senderEmail)throws Exception{JsonObject r=new JsonObject();r.addProperty("senderEmail",senderEmail);return GSON.fromJson(post("/v1/locations/gmail/status",r,true,true),GmailConnectionStatus.class);}
    public static GmailAuthorizationStart beginGmailAuthorization(String senderEmail,String redirectUri)throws Exception{JsonObject r=new JsonObject();r.addProperty("senderEmail",senderEmail);r.addProperty("redirectUri",redirectUri);return GSON.fromJson(post("/v1/locations/gmail/begin",r,true,true),GmailAuthorizationStart.class);}
    public static GmailConnectionStatus completeGmailAuthorization(String state,String code)throws Exception{JsonObject r=new JsonObject();r.addProperty("state",state);r.addProperty("code",code);return GSON.fromJson(post("/v1/locations/gmail/complete",r,true,true),GmailConnectionStatus.class);}
    public static GmailConnectionStatus disconnectGmail(String senderEmail)throws Exception{JsonObject r=new JsonObject();r.addProperty("senderEmail",senderEmail);return GSON.fromJson(post("/v1/locations/gmail/disconnect",r,true,true),GmailConnectionStatus.class);}
    public static GmailTestResult sendGmailTest(int locationId,String recipientEmail)throws Exception{JsonObject r=new JsonObject();r.addProperty("locationId",locationId);r.addProperty("recipientEmail",recipientEmail);return GSON.fromJson(post("/v1/locations/gmail/test",r,true,true),GmailTestResult.class);}
    public static ReportDataService.FilterOptions loadReportOptions()throws Exception{return GSON.fromJson(post("/v1/reports/options",new JsonObject(),true,true).get("options"),ReportDataService.FilterOptions.class);}
    public static ReportDataService.Snapshot loadReportSnapshot(ReportDataService.Filters filters,boolean allRevenue)throws Exception{JsonObject r=new JsonObject();r.add("filters",GSON.toJsonTree(filters));r.addProperty("allRevenue",allRevenue);return GSON.fromJson(post("/v1/reports/load",r,true,true).get("snapshot"),ReportDataService.Snapshot.class);}
    public static OrderReport loadOrderReport(java.time.ZonedDateTime from,java.time.ZonedDateTime to)throws Exception{return GSON.fromJson(post("/v1/reports/orders",range(from,to),true,true),OrderReport.class);}
    public static InvoiceReport loadInvoiceReport(java.time.ZonedDateTime from,java.time.ZonedDateTime to)throws Exception{return GSON.fromJson(post("/v1/reports/invoices",range(from,to),true,true),InvoiceReport.class);}
    private static JsonObject range(java.time.ZonedDateTime from,java.time.ZonedDateTime to){JsonObject r=new JsonObject();r.addProperty("from",from.toString());r.addProperty("to",to.toString());return r;}
    public static List<MaintenancePart> loadMaintenanceParts(String search)throws Exception{JsonObject r=new JsonObject();r.addProperty("search",search);JsonObject d=post("/v1/maintenance/parts/list",r,true,true);MaintenancePart[]a=GSON.fromJson(d.getAsJsonArray("parts"),MaintenancePart[].class);return a==null?List.of():List.of(a);}
    public static int saveMaintenancePart(MaintenancePart r,String key)throws Exception{return post("/v1/maintenance/parts/save",GSON.toJsonTree(r).getAsJsonObject(),true,true,Map.of("Idempotency-Key",key)).get("partId").getAsInt();}
    public static void deleteMaintenancePart(int id,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("partId",id);post("/v1/maintenance/parts/delete",r,true,true,Map.of("Idempotency-Key",key));}
    public static LanMachineService.State loadMachineState(String search)throws Exception{JsonObject r=new JsonObject();r.addProperty("search",search==null?"":search);return GSON.fromJson(post("/v1/maintenance/machines/state",r,true,true).get("state"),LanMachineService.State.class);}
    public static LanMachineService.Detail loadMachineDetail(int id)throws Exception{JsonObject r=new JsonObject();r.addProperty("machineId",id);return GSON.fromJson(post("/v1/maintenance/machines/detail",r,true,true).get("detail"),LanMachineService.Detail.class);}
    public static int saveMachine(LanMachineService.Machine machine,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action","SAVE");r.add("machine",GSON.toJsonTree(machine));return post("/v1/maintenance/machines/update",r,true,true,Map.of("Idempotency-Key",key)).get("machineId").getAsInt();}
    public static void updateMachineLink(String action,Integer machineId,Integer partId,Long linkId,String notes,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);if(machineId!=null)r.addProperty("machineId",machineId);if(partId!=null)r.addProperty("partId",partId);if(linkId!=null)r.addProperty("linkId",linkId);if(notes!=null)r.addProperty("notes",notes);post("/v1/maintenance/machines/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static LanMaintenanceWorkflowService.State loadMaintenanceWorkflow(String search,String filter)throws Exception{JsonObject r=new JsonObject();r.addProperty("search",search==null?"":search);r.addProperty("filter",filter==null?"Active":filter);return GSON.fromJson(post("/v1/maintenance/workflow/state",r,true,true).get("state"),LanMaintenanceWorkflowService.State.class);}
    public static LanMaintenanceWorkflowService.Detail loadMaintenanceDetail(String type,int id)throws Exception{JsonObject r=new JsonObject();r.addProperty("type",type);r.addProperty("id",id);return GSON.fromJson(post("/v1/maintenance/workflow/detail",r,true,true).get("detail"),LanMaintenanceWorkflowService.Detail.class);}
    public static int saveMaintenanceWorkflow(String action,Object value,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);r.add("SAVE_LOG".equals(action)?"log":"ticket",GSON.toJsonTree(value));return post("/v1/maintenance/workflow/update",r,true,true,Map.of("Idempotency-Key",key)).get("id").getAsInt();}
    public static void closeMaintenanceTicket(int id,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action","CLOSE_TICKET");r.addProperty("id",id);post("/v1/maintenance/workflow/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static List<CustomOrderDataService.CustomItemOption> loadCustomOrderItems()throws Exception{JsonObject d=customOrderQuery("ITEMS",new JsonObject());CustomOrderDataService.CustomItemOption[]a=GSON.fromJson(d.getAsJsonArray("items"),CustomOrderDataService.CustomItemOption[].class);return a==null?List.of():List.of(a);}
    public static List<CustomOrderQuickPicks.Option> loadCustomOrderQuickPicks() throws Exception {
        JsonObject response = customOrderQuery("QUICK_PICKS",new JsonObject());
        var options = GSON.fromJson(response.get("quickPicks"),CustomOrderQuickPicks.Option[].class);
        return options == null ? List.of() : List.of(options);
    }

    public static CustomOrderDataService.CatalogSnapshot loadCustomOrderCatalogSnapshot()throws Exception{JsonObject d=customOrderQuery("BOOTSTRAP",new JsonObject());return GSON.fromJson(d.get("catalog"),CustomOrderDataService.CatalogSnapshot.class);}
    public static List<CustomOrderDataService.VariantOption> loadCustomOrderVariants(long itemId)throws Exception{JsonObject r=new JsonObject();r.addProperty("customItemId",itemId);JsonObject d=customOrderQuery("VARIANTS",r);CustomOrderDataService.VariantOption[]a=GSON.fromJson(d.getAsJsonArray("variants"),CustomOrderDataService.VariantOption[].class);return a==null?List.of():List.of(a);}
    public static List<CustomOrderDataService.PrintMaterialOption> loadCustomOrderPrintMaterials()throws Exception{JsonObject d=customOrderQuery("PRINT_MATERIALS",new JsonObject());CustomOrderDataService.PrintMaterialOption[]a=GSON.fromJson(d.getAsJsonArray("materials"),CustomOrderDataService.PrintMaterialOption[].class);return a==null?List.of():List.of(a);}
    public static List<CustomOrderDataService.PrintSizePresetOption> loadCustomOrderPrintSizePresets(long materialId)throws Exception{JsonObject r=new JsonObject();r.addProperty("printMaterialId",materialId);JsonObject d=customOrderQuery("PRINT_PRESETS",r);CustomOrderDataService.PrintSizePresetOption[]a=GSON.fromJson(d.getAsJsonArray("presets"),CustomOrderDataService.PrintSizePresetOption[].class);return a==null?List.of():List.of(a);}
    public static List<String> loadCustomOrderDesignPlacements()throws Exception{JsonObject d=customOrderQuery("PLACEMENTS",new JsonObject());String[]a=GSON.fromJson(d.getAsJsonArray("placements"),String[].class);return a==null?List.of():List.of(a);}
    public static List<CustomOrderDataService.CustomerOption> searchCustomOrderCustomers(String search)throws Exception{JsonObject r=new JsonObject();r.addProperty("search",search==null?"":search);JsonObject d=customOrderQuery("CUSTOMERS",r);CustomOrderDataService.CustomerOption[]a=GSON.fromJson(d.getAsJsonArray("customers"),CustomOrderDataService.CustomerOption[].class);return a==null?List.of():List.of(a);}
    public static List<CustomOrderDataService.EmployeeOption> loadCustomOrderEmployees()throws Exception{JsonObject d=customOrderQuery("EMPLOYEES",new JsonObject());CustomOrderDataService.EmployeeOption[]a=GSON.fromJson(d.getAsJsonArray("employees"),CustomOrderDataService.EmployeeOption[].class);return a==null?List.of():List.of(a);}
    public static CustomOrderDataService.LookupResult lookupCustomOrderItem(String search)throws Exception{JsonObject r=new JsonObject();r.addProperty("search",search==null?"":search);JsonObject d=customOrderQuery("LOOKUP",r);return d.has("match")&&!d.get("match").isJsonNull()?GSON.fromJson(d.get("match"),CustomOrderDataService.LookupResult.class):null;}
    public static List<CustomOrderDataService.ItemSearchOption> searchCustomOrderItems(String search)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("search",search==null?"":search);
        JsonObject d=customOrderQuery("SEARCH_ITEMS",r);
        return java.util.Arrays.asList(GSON.fromJson(d.get("items"),CustomOrderDataService.ItemSearchOption[].class));
    }
    private static JsonObject customOrderQuery(String action,JsonObject request)throws Exception{request.addProperty("action",action);return post("/v1/custom-orders/catalog",request,true,true);}
    public static String saveCustomOrder(CustomOrderDataService.OrderSaveRequest request,String key)throws Exception{
        return saveCustomOrder(request,key,false);
    }
    static String saveCustomOrder(CustomOrderDataService.OrderSaveRequest request,String key,boolean oneTimeCustomer)throws Exception {
        return saveCustomOrder(request,key,oneTimeCustomer,null,null);
    }
    public static String saveCustomOrder(CustomOrderDataService.OrderSaveRequest request,String key,boolean oneTimeCustomer,
                                         String creditApprovalToken,String creditApprovalReason)throws Exception {
        return saveCustomOrder(request,key,oneTimeCustomer,creditApprovalToken,creditApprovalReason,null,null);
    }
    public static String saveCustomOrder(CustomOrderDataService.OrderSaveRequest request,String key,boolean oneTimeCustomer,
                                         String creditApprovalToken,String creditApprovalReason,
                                         StoreExpenseAccount expenseAccount,ChargeAuthorization expenseAuthorization)throws Exception {
        return saveCustomOrder(request,key,oneTimeCustomer,creditApprovalToken,creditApprovalReason,
                expenseAccount,expenseAuthorization,null,null);
    }
    public static String saveCustomOrder(CustomOrderDataService.OrderSaveRequest request,String key,boolean oneTimeCustomer,
                                         String creditApprovalToken,String creditApprovalReason,
                                         StoreExpenseAccount expenseAccount,ChargeAuthorization expenseAuthorization,
                                         UUID overrideId,String overrideDraft)throws Exception {
        JsonObject body=overrideBody(request,overrideId,overrideDraft);
        if (expenseAccount != null) {
            body.addProperty("expenseStoreId", expenseAccount.storeId());
            body.add("expenseAuthorization", GSON.toJsonTree(expenseAuthorization));
        }
        if (oneTimeCustomer) body.addProperty("oneTimeCustomer",true);
        if (creditApprovalToken != null) {
            body.addProperty("creditApprovalToken",creditApprovalToken);
            body.addProperty("creditApprovalReason",creditApprovalReason);
        }
        return post("/v1/custom-orders/create",body,true,true,Map.of("Idempotency-Key",key)).get("orderNumber").getAsString();}
    public static List<LanOrdersDashboardService.DeliveredRow> loadDeliveredCustomOrders(boolean all)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("view","DELIVERED");body.addProperty("range",all?"ALL":"7_DAYS");
        var rows=GSON.fromJson(post("/v1/custom-orders/dashboard",body,true,true).get("delivered"),LanOrdersDashboardService.DeliveredRow[].class);
        return rows==null?List.of():List.of(rows);
    }
    public static OrdersManagementReport loadOrdersManagement(java.time.LocalDate start, java.time.LocalDate end) throws Exception {
        JsonObject body=new JsonObject();
        body.addProperty("view","MANAGEMENT");
        body.addProperty("start",start.toString());
        body.addProperty("end",end.toString());
        var report=post("/v1/custom-orders/dashboard",body,true,true).get("report");
        if (report==null) throw new java.io.IOException("Update the store server to use the management dashboard.");
        return GSON.fromJson(report,OrdersManagementReport.class);
    }

    public static LanOrdersDashboardService.Dashboard loadCustomOrderDashboard()throws Exception{return GSON.fromJson(post("/v1/custom-orders/dashboard",new JsonObject(),true,true).get("dashboard"),LanOrdersDashboardService.Dashboard.class);}
    public static void assignCustomOrderProduction(long orderId,Integer employeeId,String status,String productionStatus,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("orderId",orderId);if(employeeId!=null)r.addProperty("employeeId",employeeId);r.addProperty("status",status);if(productionStatus!=null)r.addProperty("productionStatus",productionStatus);post("/v1/custom-orders/assign",r,true,true,Map.of("Idempotency-Key",key));}
    public static void assignCustomOrder(long orderId,Integer employeeId,String status,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("orderId",orderId);if(employeeId!=null)r.addProperty("employeeId",employeeId);r.addProperty("status",status);post("/v1/custom-orders/assign",r,true,true,Map.of("Idempotency-Key",key));}
    public static CustomOrderSlipData loadCustomOrderSlip(String number)throws Exception{JsonObject r=new JsonObject();r.addProperty("orderNumber",number);return GSON.fromJson(post("/v1/documents/custom-order-slip",r,true,true).get("slip"),CustomOrderSlipData.class);}
    public static TimeClockAutoCloseService.AutoCloseSettings loadTimeClockAutoCloseSettings()throws Exception{return GSON.fromJson(post("/v1/time-clock/auto-close/settings",new JsonObject(),true,true).get("settings"),TimeClockAutoCloseService.AutoCloseSettings.class);}
    public static void saveTimeClockAutoCloseSettings(TimeClockAutoCloseService.AutoCloseSettings settings,String key)throws Exception{JsonObject r=new JsonObject();r.add("settings",GSON.toJsonTree(settings));post("/v1/time-clock/auto-close/save-settings",r,true,true,Map.of("Idempotency-Key",key));}
    public static List<TimeClockAutoCloseService.PendingReview> loadPendingTimeClockReviews()throws Exception{JsonObject d=post("/v1/time-clock/auto-close/reviews",new JsonObject(),true,true);TimeClockAutoCloseService.PendingReview[] rows=GSON.fromJson(d.getAsJsonArray("reviews"),TimeClockAutoCloseService.PendingReview[].class);return rows==null?List.of():List.of(rows);}
    public static TimeClockAutoCloseService.EmployeeAutoCloseNotice loadLatestTimeClockNotice()throws Exception{JsonObject d=post("/v1/time-clock/auto-close/notice",new JsonObject(),true,true);return d.has("notice")&&!d.get("notice").isJsonNull()?GSON.fromJson(d.get("notice"),TimeClockAutoCloseService.EmployeeAutoCloseNotice.class):null;}
    public static void confirmTimeClockAutoClose(long clockId,String reason,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("clockId",clockId);r.addProperty("reason",reason);post("/v1/time-clock/auto-close/confirm",r,true,true,Map.of("Idempotency-Key",key));}
    public static void correctTimeClockAutoClose(long clockId,java.time.ZoneId zone,TimeClockAutoCloseService.Correction correction,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("clockId",clockId);r.addProperty("zoneId",zone.getId());r.add("correction",GSON.toJsonTree(correction));post("/v1/time-clock/auto-close/correct",r,true,true,Map.of("Idempotency-Key",key));}
    public static java.util.List<ManualTimeClockService.Employee> loadManualTimeClockEmployees() throws Exception {
        JsonObject response=post("/v1/time-clock/manual/employees",new JsonObject(),true,true);
        ManualTimeClockService.Employee[] employees=GSON.fromJson(response.get("employees"),ManualTimeClockService.Employee[].class);
        return employees==null?java.util.List.of():java.util.Arrays.asList(employees);
    }

    public static void setSyncBillingPeriod(long startEpochMillis)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("startEpochMillis",startEpochMillis);
        post("/v1/sync/billing-period",body,true,true);
    }
    public static long createManualTimeClock(int employeeId,TimeClockAutoCloseService.Correction entry,String key) throws Exception {
        JsonObject request=new JsonObject();
        request.addProperty("employeeId",employeeId); request.add("entry",GSON.toJsonTree(entry));
        return post("/v1/time-clock/manual/create",request,true,true,Map.of("Idempotency-Key",key)).get("clockId").getAsLong();
    }
    public static void setDailyHalfDay(int employeeId, java.time.LocalDate workDate, boolean halfDay, boolean manager, String key) throws Exception {
        JsonObject r=new JsonObject();r.addProperty("employeeId",employeeId);r.addProperty("workDate",workDate.toString());
        r.addProperty("halfDay",halfDay);r.addProperty("manager",manager);
        post("/v1/time-clock/half-day",r,true,true,Map.of("Idempotency-Key",key));
        ui.helpers.SessionDataCache.invalidate("payroll:");ui.helpers.SessionDataCache.invalidate("time-clock");
    }

    public static void correctTimeClockSession(long clockId,TimeClockAutoCloseService.Correction correction,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("clockId",clockId);r.add("correction",GSON.toJsonTree(correction));post("/v1/time-clock/correct",r,true,true,Map.of("Idempotency-Key",key));}
    public static ShiftGreetings.Card shiftGreeting(int location, ShiftGreetings.Punch punch) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("locationId", location);
        body.addProperty("action", "CURRENT");
        body.addProperty("punch", punch.name());
        return GSON.fromJson(post(ShiftGreetings.PATH, body, true, true).get("card"), ShiftGreetings.Card.class);
    }

    public static ShiftGreetings.Schedule greetingSchedule(int location, ShiftGreetings.Schedule update) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("locationId", location);
        body.addProperty("action", update == null ? "LIST" : "SAVE");
        if (update != null) {
            body.add("schedule", GSON.toJsonTree(update));
            if (GSON.toJson(body).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1_800_000)
                throw new IllegalArgumentException("Reduce the number of custom backgrounds.");
        }
        return GSON.fromJson(post(ShiftGreetings.PATH, body, true, true).get("schedule"), ShiftGreetings.Schedule.class);
    }

    public static managers.TimeClockManager.TimeClockDashboard loadTimeClockDashboard()throws Exception{return GSON.fromJson(post("/v1/time-clock/dashboard",new JsonObject(),true,true).get("dashboard"),managers.TimeClockManager.TimeClockDashboard.class);}
    public static TimeClockPunchState loadTimeClockPunchState()throws Exception{return GSON.fromJson(post("/v1/time-clock/punch-state",new JsonObject(),true,true),TimeClockPunchState.class);}
    public static void timeClockPunch(String action,String approvalToken,String approvalReason,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);if(approvalToken!=null)r.addProperty("approvalToken",approvalToken);if(approvalReason!=null)r.addProperty("approvalReason",approvalReason);post("/v1/time-clock/punch",r,true,true,Map.of("Idempotency-Key",key));}
    public static managers.TimeClockManager.PayrollDashboard loadPayrollDashboard()throws Exception{return GSON.fromJson(post("/v1/payroll/dashboard",new JsonObject(),true,true).get("dashboard"),managers.TimeClockManager.PayrollDashboard.class);}
    public static void addPayrollBonuses(List<managers.TimeClockManager.PayrollSummary> summaries,BigDecimal amount,String reason,String key)throws Exception{JsonObject r=new JsonObject();r.add("summaries",GSON.toJsonTree(summaries));r.addProperty("amount",amount);r.addProperty("reason",reason);post("/v1/payroll/bonus",r,true,true,Map.of("Idempotency-Key",key));}
    public static void markPayrollPaid(managers.TimeClockManager.PayrollSummary summary,BigDecimal amountPaid,String method,String reference,String key)throws Exception{JsonObject r=new JsonObject();r.add("summary",GSON.toJsonTree(summary));r.addProperty("amountPaid",amountPaid);r.addProperty("paymentMethod",method);if(reference!=null)r.addProperty("paymentReference",reference);post("/v1/payroll/pay",r,true,true,Map.of("Idempotency-Key",key));}
    public static BadgePrintService.EmployeeBadgeData loadEmployeeBadgeData(int userId)throws Exception{JsonObject r=new JsonObject();r.addProperty("userId",userId);return GSON.fromJson(post("/v1/employees/badge-data",r,true,true).get("employee"),BadgePrintService.EmployeeBadgeData.class);}
    public static void incrementEmployeeBadgePrintCount(int userId,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("userId",userId);post("/v1/employees/badge-printed",r,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject employeeWallet(String action,int userId)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);r.addProperty("userId",userId);return post("/v1/employees/wallet",r,true,true);}
    public static LanEmployeeAdminService.State loadEmployeeAdminState(Integer userId)throws Exception{JsonObject r=new JsonObject();if(userId!=null)r.addProperty("userId",userId);return GSON.fromJson(post("/v1/employees/admin/state",r,true,true).get("state"),LanEmployeeAdminService.State.class);}
    public static JsonObject updateEmployeeAdmin(String action,Integer userId,LanEmployeeAdminService.SaveRequest employee,List<Integer>locations,String token,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);if(userId!=null)r.addProperty("userId",userId);if(employee!=null)r.add("employee",GSON.toJsonTree(employee));if(locations!=null)r.add("locationIds",GSON.toJsonTree(locations));if(token!=null)r.addProperty("supabaseAccessToken",token);return post("/v1/employees/admin/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject employeeRegistrationAction(String action,UUID registrationId,LanEmployeeAdminService.SaveRequest employee,String reason,boolean includeRejected)throws Exception {
        JsonObject r=new JsonObject();r.addProperty("action",action);r.addProperty("includeRejected",includeRejected);
        if(registrationId!=null)r.addProperty("registrationId",registrationId.toString());
        if(employee!=null)r.add("employee",GSON.toJsonTree(employee));if(reason!=null)r.addProperty("reason",reason);
        return post("/v1/employees/registrations",r,true,true);
    }
    public static JsonObject employeeApplicationRequest(String action,UUID id,JsonObject body)throws Exception {
        JsonObject request=body==null?new JsonObject():body.deepCopy();request.addProperty("action",action);request.addProperty("registrationId",id.toString());
        return post("/v1/employees/registrations",request,true,true);
    }
    public static List<EmployeeRegistrationService.Registration> employeeRegistrations(boolean rejected)throws Exception {
        return List.of(GSON.fromJson(employeeRegistrationAction("LIST",null,null,null,rejected).get("registrations"),EmployeeRegistrationService.Registration[].class));
    }
    public static JsonObject publicationRequest(String action,JsonObject body)throws Exception{JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/publications",r,true,true);}
    public static JsonObject quotationRead(String action,JsonObject body)throws Exception{JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/quotations/read",r,true,true);}
    public static JsonObject quotationMutation(String action,JsonObject body,String key)throws Exception{JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/quotations/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static String loadQuotationDocument(String type,long id)throws Exception{return loadQuotationDocument(type,id,false);}
    public static String loadQuotationDocument(String type,long id,boolean compact)throws Exception{JsonObject r=new JsonObject();r.addProperty("compact",compact);r.addProperty("type",type);r.addProperty("documentId",id);return post("/v1/documents/quotation-invoice",r,true,true).get("text").getAsString();}
    public static LanCustomOrderCatalogAdminService.State loadCustomCatalogAdmin()throws Exception{return GSON.fromJson(post("/v1/custom-orders/admin/state",new JsonObject(),true,true).get("state"),LanCustomOrderCatalogAdminService.State.class);}
    public static long updateCustomCatalogAdmin(String action,JsonObject body,String key)throws Exception{JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/custom-orders/admin/update",r,true,true,Map.of("Idempotency-Key",key)).get("recordId").getAsLong();}
    public static JsonObject customOrderCustomerPhone(String phone)throws Exception {
        JsonObject request=new JsonObject();request.addProperty("phone",phone);return customOrderQuery("CUSTOMER_PHONE",request);
    }
    public static JsonObject overseasOrders(JsonObject request)throws Exception {
        return post("/v1/overseas-orders/workflow",request,true,true);
    }
    public static JsonObject crossStoreOrder(JsonObject request)throws Exception {
        return post("/v1/custom-orders/cross-store",request,true,true);
    }
    public static JsonObject customOrderWorkflowRead(String action,Long orderId,String search)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);if(orderId!=null)r.addProperty("orderId",orderId);if(search!=null)r.addProperty("search",search);return post("/v1/custom-orders/workflow/read",r,true,true);}
    public static JsonObject customOrderWorkflowMutation(JsonObject request,String key)throws Exception{return post("/v1/custom-orders/workflow/update",request,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject previewCustomOrderExchange(JsonObject request)throws Exception{return post("/v1/custom-orders/exchange/preview",request,true,true);}
    public static JsonObject saveCustomOrderExchange(JsonObject request,String key)throws Exception{return post("/v1/custom-orders/exchange/update",request,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject customOrderMediaRead(JsonObject request)throws Exception{return post("/v1/custom-orders/media/read",request,true,true);}
    public static JsonObject customOrderMediaMutation(JsonObject request)throws Exception{return post("/v1/custom-orders/media/update",request,true,true,Map.of("Idempotency-Key",UUID.randomUUID().toString()));}
    public static JsonObject customOrderMediaMutation(JsonObject request,String key)throws Exception{return post("/v1/custom-orders/media/update",request,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject companyCustomizationRead(String action,Integer locationId)throws Exception{
        JsonObject r=new JsonObject();r.addProperty("action",action);if(locationId!=null)r.addProperty("locationId",locationId);
        return post("/v1/configuration/read",r,true,true);
    }
    public static AppUpdateService.AppRelease loadLatestAppRelease(String platform)throws Exception{JsonObject r=new JsonObject();r.addProperty("platform",platform);JsonObject d=post(DatabaseConfig.load().mode()==data.DatabaseMode.DISPLAY?"/v1/display/update/latest":"/v1/cloud/update/latest",r,true,DatabaseConfig.load().mode()!=data.DatabaseMode.DISPLAY);return !d.has("release")||d.get("release").isJsonNull()?null:GSON.fromJson(d.get("release"),AppUpdateService.AppRelease.class);}
    public static String createUpdateDownloadUrl(String bucket,String path)throws Exception{JsonObject r=new JsonObject();r.addProperty("bucket",bucket);r.addProperty("path",path);return post(DatabaseConfig.load().mode()==data.DatabaseMode.DISPLAY?"/v1/display/update/sign":"/v1/cloud/update/sign",r,true,DatabaseConfig.load().mode()!=data.DatabaseMode.DISPLAY).get("url").getAsString();}
    public static AppUpdateService.AppRelease loadLatestStudioRelease() throws Exception {
        JsonObject request=new JsonObject();request.addProperty("platform","windows");request.addProperty("application","smartstudio");
        JsonObject reply=post("/v1/cloud/update/latest",request,true,true);
        return !reply.has("release")||reply.get("release").isJsonNull()?null:GSON.fromJson(reply.get("release"),AppUpdateService.AppRelease.class);
    }
    public static String uploadCloudFile(String bucket,String path,String contentType,byte[]bytes)throws Exception{JsonObject r=new JsonObject();r.addProperty("bucket",bucket);r.addProperty("path",path);r.addProperty("contentType",contentType);r.addProperty("bytesBase64",java.util.Base64.getEncoder().encodeToString(bytes));return post("/v1/cloud/storage/upload",r,true,true).get("url").getAsString();}
    public static String uploadManagedImage(String category,String bucket,String path,String contentType,byte[]bytes)throws Exception{JsonObject r=new JsonObject();r.addProperty("category",category);r.addProperty("bucket",bucket);r.addProperty("path",path);r.addProperty("contentType",contentType);r.addProperty("bytesBase64",java.util.Base64.getEncoder().encodeToString(bytes));return post("/v1/cloud/storage/upload",r,true,true).get("url").getAsString();}
    public static byte[] downloadEmployeeCloudFile(String url)throws Exception{JsonObject r=new JsonObject();r.addProperty("url",url);return java.util.Base64.getDecoder().decode(post("/v1/cloud/storage/download",r,true,true).get("bytesBase64").getAsString());}
    public static byte[] downloadDisplayImage(String reference)throws Exception {
        JsonObject request=new JsonObject();request.addProperty("reference",reference);
        return java.util.Base64.getDecoder().decode(post("/v1/display/image",request,true,false).get("bytesBase64").getAsString());
    }
    public static byte[] downloadImageAsset(String reference)throws Exception{JsonObject r=new JsonObject();r.addProperty("reference",reference);return java.util.Base64.getDecoder().decode(post("/v1/images/fetch",r,true,true).get("bytesBase64").getAsString());}
    public static ImageAssetState imageAssets()throws Exception{
        JsonObject data=post("/v1/images/list",new JsonObject(),true,true);
        ImageAssetRecord[] rows=GSON.fromJson(data.get("assets"),ImageAssetRecord[].class);
        ImageAssetCounts counts=GSON.fromJson(data.get("counts"),ImageAssetCounts.class);
        OneDriveSetup setup=GSON.fromJson(data.get("oneDriveSetup"),OneDriveSetup.class);
        return new ImageAssetState(rows==null?List.of():List.of(rows),counts,setup);
    }
    public static void reconcileImageAssets()throws Exception{post("/v1/images/reconcile",new JsonObject(),true,true);}
    public static void retainImageAsset(String assetId)throws Exception{JsonObject r=new JsonObject();r.addProperty("assetId",assetId);post("/v1/images/retain",r,true,true);}
    public static void purgeImageAsset(String assetId)throws Exception{JsonObject r=new JsonObject();r.addProperty("assetId",assetId);post("/v1/images/purge",r,true,true);}
    public static void beginOneDriveImageMigration()throws Exception{post("/v1/images/onedrive/begin",new JsonObject(),true,true);}
    public static void activateOneDriveImages()throws Exception{post("/v1/images/onedrive/activate",new JsonObject(),true,true);}
    public static void rollbackOneDriveImages()throws Exception{post("/v1/images/onedrive/rollback",new JsonObject(),true,true);}
    public static void configureOneDriveImages(String tenantId,String clientId,String driveId,String certificatePem,String privateKeyPem)throws Exception{JsonObject r=new JsonObject();r.addProperty("tenantId",tenantId);r.addProperty("clientId",clientId);r.addProperty("driveId",driveId);r.addProperty("certificatePem",certificatePem);r.addProperty("privateKeyPem",privateKeyPem);post("/v1/images/onedrive/configure",r,true,true);}
    public static OneDriveCertificate generateOrExportOneDriveCertificate()throws Exception{return GSON.fromJson(post("/v1/images/onedrive/certificate",new JsonObject(),true,true),OneDriveCertificate.class);}
    public static JsonObject companyCustomizationSave(String action,JsonElement settings,Integer locationId,String key)throws Exception{
        requireIdempotencyKey(key,"Configuration idempotency key is required.");JsonObject r=new JsonObject();r.addProperty("action",action);
        if(settings!=null)r.add("settings",settings);if(locationId!=null)r.addProperty("locationId",locationId);
        return post("/v1/configuration/update",r,true,true,Map.of("Idempotency-Key",key));
    }
    public static JsonObject balanceSheetWorkspace(JsonObject body)throws Exception{return post("/v1/accounting/balance-sheet/workspace",copy(body),true,true);}
    public static JsonObject balanceSheetRead(String action,JsonObject body)throws Exception{JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/accounting/balance-sheet/read",r,true,true);}
    public static JsonObject balanceSheetMutation(String action,JsonObject body,String key)throws Exception{requireIdempotencyKey(key,"Balance-sheet idempotency key is required.");JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/accounting/balance-sheet/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject queueEmail(String action,JsonObject body,String key)throws Exception{requireIdempotencyKey(key,"Email queue idempotency key is required.");JsonObject r=copy(body);r.addProperty("action",action);return post("/v1/email/queue",r,true,true,Map.of("Idempotency-Key",key));}
    public static JsonObject sendWhatsApp(JsonObject body,String key)throws Exception{requireIdempotencyKey(key,"WhatsApp send idempotency key is required.");return post("/v1/whatsapp/send",copy(body),true,false,Map.of("Idempotency-Key",key));}
    public static JsonObject loadWhatsAppConfiguration(int locationId)throws Exception{JsonObject b=new JsonObject();b.addProperty("locationId",locationId);return post("/v1/whatsapp/configuration",b,true,false);}
    public static void saveWhatsAppConfiguration(int locationId,JsonObject settings,String key)throws Exception{JsonObject b=copy(settings);b.addProperty("locationId",locationId);post("/v1/whatsapp/configuration/save",b,true,false,Map.of("Idempotency-Key",key));}
    private static JsonObject copy(JsonObject source){JsonObject out=new JsonObject();if(source!=null)for(var e:source.entrySet())out.add(e.getKey(),e.getValue());return out;}
    public static List<models.AppNotification> loadNotifications()throws Exception{JsonObject d=post("/v1/notifications/list",new JsonObject(),true,true);models.AppNotification[] rows=GSON.fromJson(d.getAsJsonArray("notifications"),models.AppNotification[].class);return rows==null?List.of():List.of(rows);}
    public static void updateNotification(String action,String notificationKey,int minutes,models.AppNotification notification,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("action",action);r.addProperty("notificationKey",notificationKey);r.addProperty("minutes",minutes);if(notification!=null)r.add("notification",GSON.toJsonTree(notification));post("/v1/notifications/update",r,true,true,Map.of("Idempotency-Key",key));}
    public static List<EmployeeScheduleService.StoreLocation> loadScheduleLocations()throws Exception{JsonObject d=post("/v1/schedule/locations",new JsonObject(),true,true);EmployeeScheduleService.StoreLocation[]a=GSON.fromJson(d.getAsJsonArray("locations"),EmployeeScheduleService.StoreLocation[].class);return a==null?List.of():List.of(a);}
    public static List<EmployeeScheduleService.Employee> loadScheduleEmployees(int locationId)throws Exception{JsonObject r=location(locationId),d=post("/v1/schedule/employees",r,true,true);EmployeeScheduleService.Employee[]a=GSON.fromJson(d.getAsJsonArray("employees"),EmployeeScheduleService.Employee[].class);return a==null?List.of():List.of(a);}
    public static List<EmployeeScheduleService.Shift> loadScheduleShifts(int locationId,boolean inactive)throws Exception{JsonObject r=location(locationId);r.addProperty("includeInactive",inactive);JsonObject d=post("/v1/schedule/shifts",r,true,true);EmployeeScheduleService.Shift[]a=GSON.fromJson(d.getAsJsonArray("shifts"),EmployeeScheduleService.Shift[].class);return a==null?List.of():List.of(a);}
    public static Map<java.time.LocalDate,List<EmployeeScheduleService.Assignment>> loadScheduleRange(int locationId,java.time.LocalDate start,java.time.LocalDate end)throws Exception{JsonObject r=range(locationId,start,end),d=post("/v1/schedule/range",r,true,true);ScheduleDay[]days=GSON.fromJson(d.getAsJsonArray("days"),ScheduleDay[].class);Map<java.time.LocalDate,List<EmployeeScheduleService.Assignment>>m=new java.util.LinkedHashMap<>();if(days!=null)for(ScheduleDay day:days)m.put(day.date(),day.assignments()==null?List.of():day.assignments());return m;}
    public static Map<java.time.LocalDate,EmployeeScheduleService.Holiday> loadScheduleHolidays(java.time.LocalDate start,java.time.LocalDate end,boolean timeClock)throws Exception{JsonObject r=new JsonObject();r.addProperty("start",start.toString());r.addProperty("end",end.toString());r.addProperty("timeClock",timeClock);JsonObject d=post("/v1/schedule/holidays",r,true,true);EmployeeScheduleService.Holiday[]a=GSON.fromJson(d.getAsJsonArray("holidays"),EmployeeScheduleService.Holiday[].class);Map<java.time.LocalDate,EmployeeScheduleService.Holiday>m=new java.util.LinkedHashMap<>();if(a!=null)for(var h:a)m.put(h.holidayDate(),h);return m;}
    public static EmployeeScheduleService.PeriodSnapshot loadScheduleSnapshot(
            int locationId, java.time.LocalDate start, java.time.LocalDate end) throws Exception {
        JsonObject data;
        try {
            data = post("/v1/schedule/snapshot", range(locationId, start, end), true, true);
        } catch (LanApiException ex) {
            if (!"INVALID_SERVER_RESPONSE".equals(ex.code()) && !"NOT_FOUND".equals(ex.code())) throw ex;
            return new EmployeeScheduleService.PeriodSnapshot(
                    loadScheduleRange(locationId, start, end),
                    loadScheduleHolidays(start, end, false));
        }
        ScheduleDay[] days = GSON.fromJson(data.getAsJsonArray("days"), ScheduleDay[].class);
        Map<java.time.LocalDate, List<EmployeeScheduleService.Assignment>> assignments = new java.util.LinkedHashMap<>();
        if (days != null) for (ScheduleDay day : days) assignments.put(day.date(),
                day.assignments() == null ? List.of() : day.assignments());
        EmployeeScheduleService.Holiday[] rows = GSON.fromJson(
                data.getAsJsonArray("holidays"), EmployeeScheduleService.Holiday[].class);
        Map<java.time.LocalDate, EmployeeScheduleService.Holiday> holidays = new java.util.LinkedHashMap<>();
        if (rows != null) for (var holiday : rows) holidays.put(holiday.holidayDate(), holiday);
        return new EmployeeScheduleService.PeriodSnapshot(assignments, holidays);
    }
    public static void updateSchedule(String action,ScheduleMutation mutation,String key)throws Exception{JsonObject r=GSON.toJsonTree(mutation).getAsJsonObject();r.addProperty("action",action);post("/v1/schedule/update",r,true,true,Map.of("Idempotency-Key",key));}
    static void assignScheduleToStore(int locationId, int destinationId, int userId, java.time.LocalDate date, String key)
            throws Exception {
        JsonObject body = GSON.toJsonTree(Map.of("action", "ASSIGN_TO_STORE", "locationId", locationId,
                "destinationLocationId", destinationId, "userId", userId, "date", date.toString())).getAsJsonObject();
        post("/v1/schedule/update", body,
                true, true, Map.of("Idempotency-Key", key));
    }
    public static void addScheduleEmployees(int locationId,java.time.LocalDate date,List<EmployeeScheduleService.Employee>employees,UUID shiftId,java.time.LocalTime lunch,String key)throws Exception{addScheduleEmployees(locationId,date,employees,shiftId,lunch,null,key);}
    public static void addScheduleEmployees(int locationId, java.time.LocalDate date, List<EmployeeScheduleService.Employee> employees,
            UUID shiftId, java.time.LocalTime lunch, Integer lunchDurationMinutes, String key) throws Exception {
        JsonObject request = range(locationId,date,date);
        request.add("employees", GSON.toJsonTree(employees));
        request.addProperty("shiftId", shiftId.toString());
        request.addProperty("lunchStart", lunch.toString());
        if (lunchDurationMinutes != null) request.addProperty("lunchDurationMinutes", lunchDurationMinutes);
        request.addProperty("action", "ADD_EMPLOYEES");
        post("/v1/schedule/update", request, true, true, Map.of("Idempotency-Key", key));
    }
    public static EmployeeScheduleService.Shift saveScheduleShift(int locationId,UUID id,String name,java.time.LocalTime start,java.time.LocalTime end,boolean active,int displayOrder,boolean propagate,String key)throws Exception{JsonObject r=location(locationId);if(id!=null)r.addProperty("shiftId",id.toString());r.addProperty("name",name);r.addProperty("startTime",start.toString());r.addProperty("endTime",end.toString());r.addProperty("active",active);r.addProperty("displayOrder",displayOrder);r.addProperty("propagate",propagate);r.addProperty("action","SAVE_SHIFT");return GSON.fromJson(post("/v1/schedule/update",r,true,true,Map.of("Idempotency-Key",key)).get("shift"),EmployeeScheduleService.Shift.class);}
    public static int clearSchedule(int locationId,java.time.LocalDate start,java.time.LocalDate end,String key)throws Exception{JsonObject r=range(locationId,start,end);r.addProperty("action","CLEAR");return post("/v1/schedule/update",r,true,true,Map.of("Idempotency-Key",key)).get("removed").getAsInt();}
    public static EmployeeAutoScheduleService.AutoScheduleProposal generateAutoSchedule(int locationId,java.time.LocalDate start,java.time.LocalDate end,java.util.Set<Integer>employees)throws Exception{return generateAutoSchedule(locationId,start,end,employees,java.util.Map.of());}
    public static EmployeeAutoScheduleService.AutoScheduleProposal generateAutoSchedule(int locationId,
            java.time.LocalDate start, java.time.LocalDate end, java.util.Set<Integer> employees,
            java.util.Map<java.time.LocalDate, java.time.LocalTime> firstLunchStarts) throws Exception {
        return generateAutoSchedule(locationId, start, end, employees, firstLunchStarts, Map.of());
    }
    public static EmployeeAutoScheduleService.AutoScheduleProposal generateAutoSchedule(int locationId,
            java.time.LocalDate start, java.time.LocalDate end, java.util.Set<Integer> employees,
            java.util.Map<java.time.LocalDate, java.time.LocalTime> firstLunchStarts,
            java.util.Map<java.time.LocalDate, Integer> minimumWorkingByDate) throws Exception {
        JsonObject request = range(locationId, start, end);
        if (employees != null) request.add("employeeIds", GSON.toJsonTree(employees));
        if (!firstLunchStarts.isEmpty()) request.add("firstLunchStarts", GSON.toJsonTree(firstLunchStarts));
        if (!minimumWorkingByDate.isEmpty()) request.add("minimumWorkingByDate", GSON.toJsonTree(minimumWorkingByDate));
        return GSON.fromJson(post("/v1/schedule/auto-generate", request, true, true).get("proposal"),
                EmployeeAutoScheduleService.AutoScheduleProposal.class);
    }
    public static int applyAutoSchedule(EmployeeAutoScheduleService.AutoScheduleProposal proposal,String key)throws Exception{JsonObject r=new JsonObject();r.add("proposal",GSON.toJsonTree(proposal));return post("/v1/schedule/auto-apply",r,true,true,Map.of("Idempotency-Key",key)).get("applied").getAsInt();}
    public static RoleAdminState loadRoleAdminState()throws Exception{return GSON.fromJson(post("/v1/security/roles/state",new JsonObject(),true,true),RoleAdminState.class);}
    public static RolePermissionSelection loadRolePermissionSelection(int roleId)throws Exception{JsonObject r=new JsonObject();r.addProperty("roleId",roleId);return GSON.fromJson(post("/v1/security/roles/selected",r,true,true),RolePermissionSelection.class);}
    public static void saveRolePermissions(int roleId,java.util.Set<String>desktop,java.util.Set<String>mobile,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("roleId",roleId);r.add("permissionKeys",GSON.toJsonTree(desktop));r.add("mobilePermissionKeys",GSON.toJsonTree(mobile));post("/v1/security/roles/save",r,true,true,Map.of("Idempotency-Key",key));}
    public static void saveRolePermissions(int roleId,java.util.Set<String>desktop,java.util.Set<String>mobile,String description,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("roleId",roleId);r.add("permissionKeys",GSON.toJsonTree(desktop));r.add("mobilePermissionKeys",GSON.toJsonTree(mobile));r.addProperty("description",description);post("/v1/security/roles/save",r,true,true,Map.of("Idempotency-Key",key));}
    public static RoleRecord addRole(String name,Integer sourceRoleId,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("name",name);if(sourceRoleId!=null)r.addProperty("sourceRoleId",sourceRoleId);return GSON.fromJson(post("/v1/security/roles/add",r,true,true,Map.of("Idempotency-Key",key)),RoleRecord.class);}
    public static RoleRecord addRole(String name,String key)throws Exception{JsonObject r=new JsonObject();r.addProperty("name",name);return GSON.fromJson(post("/v1/security/roles/add",r,true,true,Map.of("Idempotency-Key",key)),RoleRecord.class);}
    private static JsonObject location(int id){JsonObject r=new JsonObject();r.addProperty("locationId",id);return r;}
    private static JsonObject range(int id,java.time.LocalDate start,java.time.LocalDate end){JsonObject r=location(id);r.addProperty("start",start.toString());r.addProperty("end",end.toString());return r;}

    public static ItemCustomerAccess.Filter itemAccess(Integer customer) throws Exception {
        var body=new JsonObject();
        if(customer!=null) body.addProperty("customerId",customer);
        return GSON.fromJson(post("/v1/items/customer-access",body,true,true).get("filter"),ItemCustomerAccess.Filter.class);
    }

    public static ItemCustomerAccess.Editor editAccess(String kind,long id) throws Exception {
        var body=new JsonObject();
        body.addProperty("kind",kind);
        body.addProperty("id",id);
        return GSON.fromJson(post("/v1/items/customer-access",body,true,true).get("editor"),ItemCustomerAccess.Editor.class);
    }

    public static SavedProduct saveProductWithAccess(ProductSaveRequest request, String key, ItemCustomerAccess.Rule rule) throws Exception {
        JsonObject body=GSON.toJsonTree(request).getAsJsonObject();
        if(rule!=null) body.add("customerAccess",GSON.toJsonTree(rule));
        String path=request.productId()==null?"/v1/products/create":"/v1/products/update";
        return GSON.fromJson(post(path,body,true,true,Map.of("Idempotency-Key",key)),SavedProduct.class);
    }

    private static SavedProduct saveProduct(String path, ProductSaveRequest request,
                                             String idempotencyKey) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Item idempotency key is required.");
        return GSON.fromJson(post(path, GSON.toJsonTree(request).getAsJsonObject(), true, true,
                Map.of("Idempotency-Key", idempotencyKey)), SavedProduct.class);
    }

    public static JsonObject salesTasksRead(JsonObject request)throws Exception {
        return post("/v1/sales-tasks/read",request,true,true);
    }
    public record DisplayWorkQueueSnapshot(OrdersWorkQueueService.Snapshot queue, DisplayPowerSchedule displaySchedule) { }

    public static DisplayWorkQueueSnapshot loadDisplayWorkQueue() throws Exception {
        return GSON.fromJson(post("/v1/display/work-queue", new JsonObject(), true, false), DisplayWorkQueueSnapshot.class);
    }
    public static OrdersWorkQueueService.Snapshot loadOrdersWorkQueue()throws Exception {
        return GSON.fromJson(post("/v1/orders/work-queue",new JsonObject(),true,true).get("queue"),OrdersWorkQueueService.Snapshot.class);
    }
    public static JsonObject salesTasksUpdate(JsonObject request,String key)throws Exception {
        requireIdempotencyKey(key,"A sales task idempotency key is required.");
        return post("/v1/sales-tasks/update",request,true,true,Map.of("Idempotency-Key",key));
    }
    public static CheckoutResult checkout(CheckoutRequest checkout, String idempotencyKey) throws Exception {
        return checkout(checkout, idempotencyKey, null, null);
    }

    public static CheckoutResult checkout(CheckoutRequest checkout, String idempotencyKey,
                                          UUID overrideId, String draft) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Checkout idempotency key is required.");
        JsonObject data = post("/v1/sales/checkout", overrideBody(checkout, overrideId, draft),
                true, true, Map.of("Idempotency-Key", idempotencyKey));
        return GSON.fromJson(data, CheckoutResult.class);
    }

    public record TransactionOverride(UUID id, String issuerName, String reason, List<String> permissions,
                                      String activeUntil) { }

    public static TransactionOverride attachOverrideCode(String code, String workflow, String target) throws Exception {
        return attachOverrideCode(code, workflow, target, null);
    }

    public static TransactionOverride attachOverrideCode(String code, String workflow, String target,
                                                          String permission) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("code", code);
        body.addProperty("workflow", workflow);
        body.addProperty("target", target);
        if (permission != null) body.addProperty("permission", permission);
        return GSON.fromJson(post("/v1/overrides/attach", body, true, true), TransactionOverride.class);
    }

    public static void endOverrideCode(UUID id) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("id", id.toString());
        post("/v1/overrides/end", body, true, true);
    }

    private static JsonObject overrideBody(Object request, UUID overrideId, String draft) {
        JsonObject body = GSON.toJsonTree(request).getAsJsonObject();
        if (overrideId != null) {
            body.addProperty("remoteOverrideId", overrideId.toString());
            if (draft != null) body.addProperty("overrideDraftId", draft);
        }
        return body;
    }

    public static List<SaleSearchResult> searchSalesForReturn(String query) throws Exception {
        return searchSalesForReturn(query,null);
    }
    public static List<SaleSearchResult> searchSalesForReturn(String query,Integer sourceLocationId)throws Exception{
        JsonObject request = new JsonObject();
        request.addProperty("query", query == null ? "" : query);
        if(sourceLocationId!=null)request.addProperty("sourceLocationId",sourceLocationId);
        JsonObject data = post("/v1/sales/search", request, true, true);
        SaleSearchResult[] sales = GSON.fromJson(data.getAsJsonArray("sales"), SaleSearchResult[].class);
        return sales == null ? List.of() : List.of(sales);
    }

    public static List<SaleSearchResult> advancedSearchSalesForReturn(
            String saleDate, String itemQuery, Integer sourceLocationId) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("saleDate", saleDate == null ? "" : saleDate);
        request.addProperty("itemQuery", itemQuery == null ? "" : itemQuery);
        if (sourceLocationId != null) request.addProperty("sourceLocationId", sourceLocationId);
        JsonObject data = post("/v1/sales/advanced-return-search", request, true, true);
        SaleSearchResult[] sales = GSON.fromJson(data.getAsJsonArray("sales"), SaleSearchResult[].class);
        return sales == null ? List.of() : List.of(sales);
    }

    public static List<CrossStoreStoreOption> loadReturnStores()throws Exception{
        JsonObject data=post("/v1/sales/return-stores",new JsonObject(),true,true);
        CrossStoreStoreOption[] stores=GSON.fromJson(data.getAsJsonArray("stores"),CrossStoreStoreOption[].class);
        return stores==null?List.of():List.of(stores);
    }

    public static ReturnSaleDetails loadReturnSaleDetails(int saleId) throws Exception {
        return loadReturnSaleDetails(saleId,null);
    }
    public static ReturnSaleDetails loadReturnSaleDetails(int saleId,Integer sourceLocationId)throws Exception{
        JsonObject request = new JsonObject();
        request.addProperty("saleId", saleId);
        if(sourceLocationId!=null)request.addProperty("sourceLocationId",sourceLocationId);
        return GSON.fromJson(post("/v1/sales/return-details", request, true, true),
                ReturnSaleDetails.class);
    }

    public static RefundResult refund(RefundRequest refund, String idempotencyKey) throws Exception {
        requireIdempotencyKey(idempotencyKey, "Return idempotency key is required.");
        JsonObject data = post("/v1/sales/refund", GSON.toJsonTree(refund).getAsJsonObject(),
                true, true, Map.of("Idempotency-Key", idempotencyKey));
        return GSON.fromJson(data, RefundResult.class);
    }

    public static JsonObject loyaltyRead(JsonObject request)throws Exception {return post("/v1/loyalty/read",request,true,true);}
    public static JsonObject loyaltyUpdate(JsonObject request,String key)throws Exception {requireIdempotencyKey(key,"Loyalty idempotency key is required.");return post("/v1/loyalty/update",request,true,true,Map.of("Idempotency-Key",key));}
    public static LoyaltyPolicy.Settings loadLoyaltySettings()throws Exception {JsonObject r=new JsonObject();r.addProperty("action","SETTINGS");return GSON.fromJson(loyaltyRead(r).get("settings"),LoyaltyPolicy.Settings.class);}
    public static LoyaltyPolicy.Settings saveLoyaltySettings(LoyaltyPolicy.Settings settings,String key)throws Exception {JsonObject r=new JsonObject();r.addProperty("action","SETTINGS");r.add("settings",GSON.toJsonTree(settings));return GSON.fromJson(loyaltyUpdate(r,key).get("settings"),LoyaltyPolicy.Settings.class);}
    public static JsonObject loyaltyBalance(int customer)throws Exception {JsonObject r=new JsonObject();r.addProperty("action","BALANCE");r.addProperty("customerId",customer);return loyaltyRead(r);}
    public static JsonObject loyaltySalePreview(CheckoutRequest checkout)throws Exception {
        return loyaltySalePreview(checkout, null, null);
    }
    public static JsonObject loyaltySalePreview(CheckoutRequest checkout, UUID overrideId, String draft)throws Exception {
        JsonObject request=new JsonObject();
        request.addProperty("action","SALE_PREVIEW");
        request.add("checkout",overrideBody(checkout,overrideId,draft));
        return loyaltyRead(request);
    }

    public static ReceiptData loadSaleReceipt(int saleId, BigDecimal cashCollected,
                                              BigDecimal changeDue) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("saleId", saleId);
        ReceiptPayload payload = GSON.fromJson(post("/v1/sales/receipt", request, true, true), ReceiptPayload.class);
        List<ReceiptItem> items = new ArrayList<>();
        if (payload.items() != null) {
            for (ReceiptItemPayload item : payload.items()) {
                items.add(new ReceiptItem(item.name(), item.sku(), item.quantity(), item.originalUnitPrice(),
                        item.finalUnitPrice(), item.discountPercent(), item.lineTotal()));
            }
        }
        return new ReceiptData(payload.saleId(), payload.receiptNumber(),
                new Timestamp(payload.saleTimeEpochMillis()), payload.storeName(), payload.cashierName(),
                payload.customerName(), payload.accountNumber(), payload.paymentMethod(), payload.paymentStatus(),
                payload.deviceId(), payload.subtotalAmount(), payload.discountPercent(), payload.discountAmount(),
                payload.vatAmount(), payload.vatRatePercent(), payload.vatMode(), payload.totalAmount(),
                payload.amountPaid(), payload.returnedAmount(), cashCollected, changeDue, items,payload.representativeName(),payload.accountBalance()).withLoyaltySummary(payload.loyaltySummary()).withTaskPaymentSummary(payload.taskPaymentSummary());
    }

    public static void logout() {
        try {
            post("/v1/sessions/logout", new JsonObject(), true, true);
        } catch (Exception ignored) {
            // Local logout still clears the employee session during a LAN outage.
        } finally {
            SecureCredentialStore.delete(API_SESSION_SECRET);
            cachedEmployeeSession = null;
            SessionDataCache.clear();
        }
    }

    /** Clears local credentials immediately and invalidates the captured server session without delaying Swing. */
    public static void logoutWithoutWaiting() {
        HttpClient client = null;
        HttpRequest request = null;
        try {
            String device = cachedDeviceToken;
            String session = cachedEmployeeSession;
            URI endpoint = cachedBaseUri;
            client = cachedPinnedClient;
            if (device != null && session != null && endpoint != null && client != null) {
                request = HttpRequest.newBuilder(endpoint.resolve("/v1/sessions/logout"))
                        .timeout(TIMEOUT)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .header("X-SmartStock-Device", device)
                        .header("Authorization", "Bearer " + session)
                        .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                        .build();
            }
        } catch (Exception ignored) {
            // Local logout remains authoritative for this workstation.
        } finally {
            SecureCredentialStore.delete(API_SESSION_SECRET);
            cachedEmployeeSession = null;
            SessionDataCache.clear();
        }
        HttpClient capturedClient = client;
        HttpRequest capturedRequest = request;
        if (capturedClient != null && capturedRequest != null) {
            UiTaskRunner.supplyAsync(() -> {
                long started = System.nanoTime();
                try {
                    capturedClient.send(capturedRequest, HttpResponse.BodyHandlers.discarding());
                    PerformanceDiagnostics.record("lan", "/v1/sessions/logout", started, true, 0);
                } catch (Exception ex) {
                    PerformanceDiagnostics.record("lan", "/v1/sessions/logout", started, false, -1);
                }
                return null;
            });
        }
    }

    public static boolean isPaired() {
        return deviceToken() != null && fingerprint() != null;
    }

    private static void requireIdempotencyKey(String value, String message) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(message);
    }

    public static boolean shouldRenewDeviceCredential() {
        try {
            String value = SecureCredentialStore.read(API_TOKEN_EXPIRES_SECRET);
            return value != null && Instant.parse(value).minus(Duration.ofDays(30)).isBefore(Instant.now());
        } catch (Exception ex) {
            return false;
        }
    }

    /** Silently renews at day 60; the old token remains valid during the grace window. */
    public static boolean renewDeviceCredentialIfDue() throws Exception {
        if (!isPaired() || !shouldRenewDeviceCredential()) return false;
        JsonObject data;
        try {
            data = post("/v1/devices/rotate", new JsonObject(), true, false);
        } catch (LanApiException ex) {
            if ("ROTATION_NOT_DUE".equals(ex.code())) return false;
            throw ex;
        }
        String replacement = DeviceCredentialService.decryptLanEnvelope(
                data.get("credentialEnvelope").getAsString());
        SecureCredentialStore.write(DeviceCredentialService.LAN_API_TOKEN_SECRET, replacement);
        cachedDeviceToken = replacement;
        SecureCredentialStore.write(API_TOKEN_EXPIRES_SECRET, data.get("expiresAt").getAsString());
        resetTransport(false, false);
        return true;
    }

    private static LoginResult saveSession(JsonObject data) throws Exception {
        String session = data.get("sessionToken").getAsString();
        saveEmployeeSession(session,
                data.has("persistentLoginAllowed") && data.get("persistentLoginAllowed").getAsBoolean());
        return GSON.fromJson(data, LoginResult.class);
    }

    private static Probe probeUntrusted(URI endpoint) throws Exception {
        BlockingCallGuard.check("LAN health probe");
        long started = System.nanoTime();
        String reachableHost = RemoteAdminPolicy.isRemoteAdminClient()
                ? endpoint.getHost() : resolvableServerHost(endpoint.getHost());
        if (!java.util.Objects.equals(reachableHost, endpoint.getHost())) {
            endpoint = new URI(endpoint.getScheme(), endpoint.getUserInfo(), reachableHost,
                    endpoint.getPort(), endpoint.getPath(), endpoint.getQuery(), endpoint.getFragment());
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/v1/health"))
                .timeout(TIMEOUT).GET().build();
        HttpResponse<String> response;
        try {
            response = (RemoteAdminPolicy.isRemoteAdminClient()
                    ? HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
                    : untrustedBootstrapClient()).send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            PerformanceDiagnostics.record("lan", "/v1/health", started, true, -1);
        } catch (Exception ex) {
            PerformanceDiagnostics.record("lan", "/v1/health", started, false, -1);
            throw ex;
        }
        JsonObject data = responseData(response);
        String advertised = data.get("certificateFingerprint").getAsString();
        if (!RemoteAdminPolicy.isRemoteAdminClient()) {
            String presented = peerFingerprint(response.sslSession().orElseThrow()
                    .getPeerCertificates()[0].getEncoded());
            if (!LanSecurity.constantTimeEquals(presented, advertised)) {
                throw new IllegalStateException("The server certificate fingerprint did not match its health response.");
            }
        }
        Integer locationId = data.has("locationId") && !data.get("locationId").isJsonNull()
                ? data.get("locationId").getAsInt() : null;
        return new Probe(advertised, optionalString(data, "pairingProof"),
                optionalString(data, "previousPairingProof"), locationId,
                optionalString(data, "companyName"),
                data.has("localSchemaReady") && data.get("localSchemaReady").getAsBoolean());
    }

    public static JsonObject storefrontStatus() throws Exception {return post("/v1/storefront/status",new JsonObject(),true,true);}
    public static JsonObject webStatus() throws Exception {return post("/v1/web/status",new JsonObject(),true,true);}
    public static JsonObject webControl(String service,String action,String key) throws Exception {
        JsonObject body=new JsonObject();body.addProperty("service",service);body.addProperty("action",action);
        return post("/v1/web/mutation",body,true,true,Map.of("Idempotency-Key",key));
    }
    public static JsonObject storefrontAdmin(JsonObject body,String key) throws Exception {
        return post("/v1/storefront/mutation",body,true,true,Map.of("Idempotency-Key",key));
    }
    public static JsonObject storefrontQuoteFile(UUID fileId)throws Exception{
        JsonObject body=new JsonObject();body.addProperty("fileId",fileId.toString());
        return post("/v1/storefront/quote-file",body,true,true);
    }

    public static JsonObject studioTemplates(JsonObject request)throws Exception{return post("/v1/studio/templates",request,true,true);}
    public static List<SublimationTemplate> studioSublimationTemplates()throws Exception {
        return studioSublimationCatalog().templates();
    }
    public static SublimationCatalog studioSublimationCatalog() throws Exception {
        return GSON.fromJson(post("/v1/studio/sublimation-catalog",new JsonObject(),true,true), SublimationCatalog.class);
    }
    public record SublimationCatalog(List<SublimationTemplate> templates, boolean setupSupported, boolean canEditSetup,
                                     int locationId, boolean modelSupported) {
        public SublimationCatalog(List<SublimationTemplate> templates, boolean setupSupported, boolean canEditSetup,
                                  int locationId) {
            this(templates, setupSupported, canEditSetup, locationId, false);
        }
    }
    public record SublimationSetup(long revision, List<publishing.SublimationSurface> surfaces, Map<String,String> photos,
                                   publishing.SublimationModel model) {
        public SublimationSetup(long revision, List<publishing.SublimationSurface> surfaces, Map<String,String> photos) {
            this(revision, surfaces, photos, null);
        }
    }
    public static void saveStudioSublimationSize(int location, SublimationTemplate before, SublimationTemplate sized) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("locationId", location);
        body.add("expected", GSON.toJsonTree(before));
        body.addProperty("templateWidth", sized.width());
        body.addProperty("templateHeight", sized.height());
        body.addProperty("templateUnit", sized.unit());
        post(StudioSublimationCatalog.SIZE_PATH, body, true, true);
    }

    public static SublimationSetup studioSublimationSetup(int location, SublimationTemplate template, SublimationSetup update) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("locationId", location);
        body.addProperty("itemId", template.itemId());
        if (template.variantId() != null) body.addProperty("variantId", template.variantId());
        if (update != null) body.add("setup", GSON.toJsonTree(update));
        return GSON.fromJson(post(StudioSublimationCatalog.SETUP_PATH,body,true,true).get("setup"), SublimationSetup.class);
    }
    public record SublimationTemplate(long itemId, Long variantId, String product, String variant, String color,
                                      BigDecimal width, BigDecimal height, String unit, HeatingSettings[] heatingPresets,
                                      String productSize) {
        public SublimationTemplate(long itemId, Long variantId, String product, String variant, String color,
                                   BigDecimal width, BigDecimal height, String unit, HeatingSettings[] heatingPresets) {
            this(itemId,variantId,product,variant,color,width,height,unit,heatingPresets,null);
        }

        public SublimationTemplate(long itemId, Long variantId, String product, String variant, String color,
                                   BigDecimal width, BigDecimal height, String unit) {
            this(itemId,variantId,product,variant,color,width,height,unit,null);
        }
    }
    public static JsonObject studioDriveCatalog(String kind)throws Exception{
        JsonObject request=new JsonObject();request.addProperty("kind",kind);
        try{return post("/v1/studio/drive-catalog",request,true,true);}
        catch(LanApiException failure){
            if(!missingStudioDriveEndpoint(failure))throw failure;
            JsonObject disabled=new JsonObject();disabled.addProperty("enabled",false);return disabled;
        }
    }
    static boolean missingStudioDriveEndpoint(LanApiException failure){
        return failure.statusCode()==404&&java.util.Set.of("NOT_FOUND","INVALID_SERVER_RESPONSE").contains(failure.code());
    }
    public static JsonObject studioFonts(JsonObject request)throws Exception{return post("/v1/studio/fonts",request,true,true);}
    public static JsonObject studioPhoneCapture(JsonObject request)throws Exception{return post("/v1/studio/phone-capture",request,true,true);}
    public static JsonObject sharedLabelPrinter(JsonObject request, boolean employee) throws Exception {
        return post("/v1/printers/labels", request, true, employee);
    }

    public static JsonObject studioImageGeneration(JsonObject request) throws Exception {
        return post(StudioImageGeneration.PATH, request, true, true);
    }

    public static JsonObject studioPhotoQueue(JsonObject request)throws Exception{return post("/v1/studio/photo-queue",request,true,true);}
    public static JsonObject studioDocumentQueue(JsonObject request)throws Exception{return post(StudioDocumentQueue.PATH,request,true,true);}

    public static JsonObject studioBranding() throws Exception {
        return post("/v1/studio/branding", new JsonObject(), true, RemoteAdminPolicy.isRemoteAdminClient());
    }

    private static boolean studioClient() {return "smartstudio".equals(System.getProperty("smartstock.client.application"));}
    public static void verifyStudioPairing() throws Exception {post("/v1/studio/device-status",new JsonObject(),true,false);}

    public static void installStudioPdfOcr() throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("family", "pdf-ocr");
        post("/v1/studio/models/install", body, true, true);
    }

    public static JsonObject studioModels(boolean refresh) throws Exception {
        return post(refresh ? "/v1/studio/models/refresh" : "/v1/studio/models/status", new JsonObject(), true, true);
    }

    public static void installStudioModel(StudioQuality quality) throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("quality", quality.name());
        post("/v1/studio/models/install", body, true, true);
    }

    public static void installStudioEnhancementModel() throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("family", "enhancement");
        post("/v1/studio/models/install", body, true, true);
    }

    public static byte[] transformStudioPhoto(byte[] bytes, StudioQuality quality, boolean cleanEdges,
                                             boolean removeBackground, int scale) throws Exception {
        return transformStudioPhoto(bytes,quality,cleanEdges,removeBackground,scale,"AUTO",null,null);
    }
    public static JsonObject studioProgress(String id,boolean cancel)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("requestId",id);body.addProperty("cancel",cancel);
        return post("/v1/studio/progress",body,true,true);
    }
    public static byte[] transformStudioPhoto(byte[] bytes,StudioQuality quality,boolean cleanEdges,
                                             boolean removeBackground,int scale,String mode,String requestId,
                                             java.util.function.Consumer<JsonObject> progress)throws Exception {
        StudioBackgroundService.validate(bytes);
        if (scale != 1) StudioImageEnhancer.validateScale(scale);
        if (!removeBackground && scale == 1) throw new IllegalArgumentException("Choose background removal or enhancement.");
        JsonObject body = new JsonObject();
        body.addProperty("bytesBase64", java.util.Base64.getEncoder().encodeToString(bytes));
        body.addProperty("quality", quality.name()); body.addProperty("cleanEdges", cleanEdges);
        body.addProperty("removeBackground", removeBackground); body.addProperty("scale", scale);
        body.addProperty("processingMode",mode);
        java.util.concurrent.ScheduledExecutorService poller=null;
        if(requestId!=null&&progress!=null){
            body.addProperty("requestId",requestId);
            poller=java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"studio-progress");t.setDaemon(true);return t;});
            poller.scheduleWithFixedDelay(()->{try{progress.accept(studioProgress(requestId,false));}catch(Exception ignored){}},1,1,java.util.concurrent.TimeUnit.SECONDS);
        }
        try{return java.util.Base64.getDecoder().decode(post("/v1/studio/remove-background", body, true, true).get("bytesBase64").getAsString());}
        finally{if(poller!=null)poller.shutdownNow();}
    }

    public static byte[] removeStudioBackground(byte[] bytes) throws Exception {
        return removeStudioBackground(bytes, StudioQuality.FAST, false);
    }

    public static byte[] removeStudioBackground(byte[] bytes, StudioQuality quality, boolean cleanEdges) throws Exception {
        return processStudioPhoto(bytes, quality, cleanEdges, false);
    }

    public static byte[] createStudioReviewJpeg(byte[] bytes) throws Exception {
        return processStudioPhoto(bytes, StudioQuality.FAST, false, true);
    }

    private static byte[] processStudioPhoto(byte[] bytes, StudioQuality quality, boolean cleanEdges, boolean review) throws Exception {
        StudioBackgroundService.validate(bytes);
        JsonObject body = new JsonObject();
        body.addProperty("bytesBase64", java.util.Base64.getEncoder().encodeToString(bytes));
        body.addProperty("quality", quality.name());
        body.addProperty("cleanEdges", cleanEdges);
        if (review) body.addProperty("output", "review-jpeg");
        return java.util.Base64.getDecoder().decode(post("/v1/studio/remove-background", body, true, true).get("bytesBase64").getAsString());
    }

    public static String checkStudioPdfOcr() throws Exception {
        return postStudioPdfOcr(StudioPdfOcrService.STATUS_PATH, new JsonObject())
                .get("language").getAsString();
    }

    public static String recognizeStudioPdfPage(byte[] png) throws Exception {
        if (png.length > StudioPdfOcrService.MAX_PNG_BYTES)
            throw new IllegalArgumentException("This page is too large for OCR. Crop it or use a smaller scan.");
        JsonObject body = new JsonObject();
        body.addProperty("pngBase64", java.util.Base64.getEncoder().encodeToString(png));
        return postStudioPdfOcr(StudioPdfOcrService.PATH, body).get("tsv").getAsString();
    }

    private static JsonObject postStudioPdfOcr(String path, JsonObject body) throws Exception {
        try {
            return post(path, body, true, true);
        } catch (LanApiException ex) {
            if (ex.statusCode() == 404 && ("INVALID_SERVER_RESPONSE".equals(ex.code()) || "NOT_FOUND".equals(ex.code())))
                throw new LanApiException("OCR_SERVER_UPDATE_REQUIRED",
                        "Update the SmartStock store server to use SmartStudio PDF OCR.", false, 404);
            throw ex;
        }
    }

    static Duration postTimeout(String path, boolean imageUpload) {
        if ("/v1/web/mutation".equals(path)) return Duration.ofSeconds(90);
        if (StudioPdfOcrService.PATH.equals(path)) return Duration.ofMinutes(4);
        if (StudioPdfOcrService.STATUS_PATH.equals(path)) return Duration.ofSeconds(25);
        if ("/v1/studio/remove-background".equals(path)) return Duration.ofMinutes(30);
        // The first status request after a restart verifies installed models from disk.
        if ("/v1/studio/models/refresh".equals(path) || "/v1/studio/models/status".equals(path))
            return Duration.ofSeconds(75);
        // Reconciliation includes reference discovery plus a 30-second transfer batch.
        // A single cloud transfer can also take up to its own 90-second deadline.
        if ("/v1/images/reconcile".equals(path)) return Duration.ofMinutes(5);
        return imageUpload ? IMAGE_UPLOAD_TIMEOUT : TIMEOUT;
    }

    private static JsonObject post(String path, JsonObject body, boolean deviceAuth, boolean employeeAuth) throws Exception {
        return post(path, body, deviceAuth, employeeAuth, Map.of());
    }

    private static JsonObject remoteOverridePayload(String path, JsonObject body) {
        if (!REMOTE_OVERRIDE_MUTATIONS.contains(path)) return body;
        JsonObject copy = body.deepCopy();
        collectRemoteOverrides(copy, copy);
        return copy;
    }

    private static void collectRemoteOverrides(com.google.gson.JsonElement element, JsonObject request) {
        if (element.isJsonArray()) {
            for (var value : element.getAsJsonArray()) collectRemoteOverrides(value, request);
        } else if (element.isJsonObject()) {
            var fields = new ArrayList<>(element.getAsJsonObject().entrySet());
            for (var field : fields) {
                var value = field.getValue();
                if (field.getKey().toLowerCase(java.util.Locale.ROOT).endsWith("approvaltoken")
                        && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                        && value.getAsString().startsWith("REMOTE_OVERRIDE:")) {
                    String[] binding = value.getAsString().split(":", 3);
                    if (binding.length != 3 || (request.has("remoteOverrideId")
                            && !request.get("remoteOverrideId").getAsString().equals(binding[1]))) {
                        throw new IllegalArgumentException("Use one override code for this transaction.");
                    }
                    request.addProperty("remoteOverrideId", binding[1]);
                    request.addProperty("overrideDraftId", binding[2]);
                    element.getAsJsonObject().addProperty(field.getKey(), "REMOTE_OVERRIDE");
                } else {
                    collectRemoteOverrides(value, request);
                }
            }
        }
    }

    private static JsonObject post(String path, JsonObject body, boolean deviceAuth, boolean employeeAuth,
                                   Map<String, String> extraHeaders) throws Exception {
        RemoteAdminPolicy.requireClientOperationAllowed(path);
        BlockingCallGuard.check("LAN " + path);
        long started = System.nanoTime();
        boolean imageUpload = "/v1/products/ad-draft".equals(path) || "/v1/products/image-coverage-assign".equals(path) || "/v1/cloud/storage/upload".equals(path) || "/v1/products/studio-import".equals(path)
                || "/v1/products/studio-source".equals(path) || "/v1/studio/remove-background".equals(path);
        URI endpoint = baseUri();
        JsonObject payload = remoteOverridePayload(path, body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint.resolve(path))
                // FINISH validates the ZIP64 artwork and queues the recovery envelope on disk.
                .timeout("/v1/studio/templates".equals(path) && body.has("action")
                        && "FINISH".equals(body.get("action").getAsString())
                        ? Duration.ofMinutes(30) : postTimeout(path, imageUpload))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(payload), StandardCharsets.UTF_8));
        extraHeaders.forEach(builder::header);
        if (deviceAuth) {
            String token = deviceToken();
            if (token == null) throw new LanApiException("DEVICE_CREDENTIAL_REQUIRED", "This register is not paired.", false);
            builder.header("X-SmartStock-Device", token);
        }
        if (employeeAuth) {
            String session = employeeSession();
            if (session == null) throw new LanApiException("SESSION_REQUIRED", "Employee login is required.", false);
            builder.header("Authorization", "Bearer " + session);
        }
        HttpClient client = pinnedClient();
        try {
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            CONNECTION_LOSS_REPORTED.set(false);
            JsonObject data = responseData(response);
            if(!path.equals("/v1/products/merge") || (body.has("action") && List.of("MERGE","SET_STOCK").contains(body.get("action").getAsString())))
                invalidateCachesAfterMutation(path);
            PerformanceDiagnostics.record("lan", path, started, true,
                    PerformanceDiagnostics.resultCount(data));
            return data;
        } catch (Exception ex) {
            PerformanceDiagnostics.record("lan", path, started, false, -1);
            if (isConnectionFailure(ex)) {
                if (path.equals("/v1/tv/play") || path.equals("/v1/tv/image")) throw ex;
                ConnectionProbe probe = confirmServerReachable(
                        attempt -> probeServerReachable(endpoint, client, attempt));
                PerformanceDiagnostics.recordLanConnectionFailure(path, started, ex, probe.failureType());
                if (imageUpload) {
                    throw new LanApiException("IMAGE_UPLOAD_UNAVAILABLE",
                            "The image upload did not finish. Check the server connection and try the photo again.", true);
                }
                throw transportFailure(DatabaseConfig.load().mode(), probe, LanApiClient::reportConnectionLoss);
            }
            throw ex;
        }
    }

    static LanApiException transportFailure(data.DatabaseMode mode, ConnectionProbe probe, Runnable onGatewayLoss) {
        // Store registers keep open carts and drafts. The server still authorizes every request.
        if (!probe.reachable() && mode == data.DatabaseMode.REMOTE_ADMIN
                && !Thread.currentThread().isInterrupted()) {
            onGatewayLoss.run();
        }
        String message = probe.reachable()
                ? "The SmartStock server is reachable again. This request was interrupted."
                : "The SmartStock server is temporarily unreachable. Check the connection and try again when it returns.";
        return new LanApiException("SERVER_UNREACHABLE", message, true);
    }

    @FunctionalInterface
    interface HealthProbe { void check(int attempt) throws Exception; }

    static ConnectionProbe confirmServerReachable(HealthProbe probe) {
        Exception failure = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                probe.check(attempt);
                return new ConnectionProbe(true, "none");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return new ConnectionProbe(false, ex.getClass().getSimpleName());
            } catch (Exception ex) {
                failure = ex;
                // Never recover around certificate rejection or configuration errors.
                if (!isConnectionFailure(ex) || ex instanceof javax.net.ssl.SSLException) break;
            }
        }
        return new ConnectionProbe(false, failure.getClass().getSimpleName());
    }

    private static void probeServerReachable(URI failedEndpoint, HttpClient failedClient, int attempt)
            throws Exception {
        HttpClient client;
        synchronized (TRANSPORT_LOCK) {
            if (!failedEndpoint.equals(cachedBaseUri)) {
                throw new IllegalStateException("The SmartStock endpoint changed.");
            }
            // Rotate the failed pool once even when several background calls fail together.
            if (cachedPinnedClient == failedClient) cachedPinnedClient = null;
            client = pinnedClient();
        }
        URI endpoint = attempt == 0 || RemoteAdminPolicy.isRemoteAdminClient()
                ? failedEndpoint : alternateProbeEndpoint(failedEndpoint, configuredServerHost());
        probeTransport(client, endpoint);
        synchronized (TRANSPORT_LOCK) {
            if (cachedPinnedClient == client && failedEndpoint.equals(cachedBaseUri)) {
                cachedBaseUri = endpoint;
                SessionDataCache.setEndpoint(endpoint.toString());
            }
        }
    }

    static URI alternateProbeEndpoint(URI endpoint, String configuredHost) throws java.net.URISyntaxException {
        // Try the paired .local name and its certificate-covered Windows alias in either direction.
        String host = endpoint.getHost();
        if (host.toLowerCase(Locale.ROOT).endsWith(".local")) {
            String alias = host.substring(0, host.length() - 6);
            if (!alias.isBlank()) return new URI("https", null, alias, endpoint.getPort(), null, null, null);
        }
        if (configuredHost != null && configuredHost.trim().equalsIgnoreCase(host + ".local")) {
            return new URI("https", null, configuredHost.trim(), endpoint.getPort(), null, null, null);
        }
        return endpoint;
    }

    /** Checks HTTPS reachability without replaying a write or waiting for database readiness. */
    static void probeTransport(HttpClient client, URI endpoint) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/v1/health"))
                .timeout(Duration.ofSeconds(5))
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .build();
        // An HTTP response also proves reachability on servers predating HEAD support.
        client.send(request, HttpResponse.BodyHandlers.discarding());
    }

    record ConnectionProbe(boolean reachable, String failureType) { }

    static boolean isConnectionFailure(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof IOException || current instanceof java.nio.channels.UnresolvedAddressException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static void reportConnectionLoss() {
        if (!CONNECTION_LOSS_REPORTED.compareAndSet(false, true)) {
            return;
        }
        try {
            connectionLossHandler.run();
        } catch (RuntimeException ignored) {
            // The original transport failure must still reach the calling workflow.
        }
    }

    public static ProductMergeService.Candidates productMergeCandidates(String search)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("action","CANDIDATES");body.addProperty("search",search);
        return GSON.fromJson(post("/v1/products/merge",body,true,true),ProductMergeService.Candidates.class);
    }
    public static List<ProductMergeService.StoreStock> productStoreStock(int product)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("action","STORE_STOCK");body.addProperty("productId",product);
        var data=post("/v1/products/merge",body,true,true);
        return List.of(GSON.fromJson(data.get("stores"),ProductMergeService.StoreStock[].class));
    }
    public static JsonObject setProductStoreStock(int product,int location,int expected,int quantity,String key)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("action","SET_STOCK");body.addProperty("productId",product);body.addProperty("locationId",location);
        body.addProperty("expectedQuantity",expected);body.addProperty("quantity",quantity);
        return post("/v1/products/merge",body,true,true,Map.of("Idempotency-Key",key));
    }
    public static JsonObject productMergeStatus()throws Exception {
        JsonObject body=new JsonObject();body.addProperty("action","STATUS");return post("/v1/products/merge",body,true,true);
    }
    public static ProductMergeService.Review reviewProductMerge(int keep,int source)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("action","REVIEW");body.addProperty("keepId",keep);body.addProperty("sourceId",source);
        return GSON.fromJson(post("/v1/products/merge",body,true,true),ProductMergeService.Review.class);
    }
    public static JsonObject mergeProducts(ProductMergeService.Review review,String key)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("action","MERGE");body.addProperty("keepId",review.keep().id());
        body.addProperty("sourceId",review.source().id());body.addProperty("fingerprint",review.fingerprint());
        return post("/v1/products/merge",body,true,true,Map.of("Idempotency-Key",key));
    }

    static void invalidateCachesAfterMutation(String path) {
        if (path == null) return;
        if (path.equals("/v1/products/tags/update") || path.equals("/v1/products/archive") || path.equals("/v1/products/restore")
                || path.equals("/v1/products/bulk-archive") || path.equals("/v1/products/merge")) {
            SessionDataCache.clear();
            InventoryCatalogCache.invalidate();
            InventoryCatalogCache.refreshAfterMutation().exceptionally(failure -> null);
            return;
        }
        boolean mutation = (path.startsWith("/v1/store-keys/") && !path.endsWith("/stores") && !path.endsWith("/list") && !path.endsWith("/history") && !path.endsWith("/resolve")) || path.endsWith("/update") || path.endsWith("/save")
                || path.endsWith("/create") || path.endsWith("/receive")
                || path.endsWith("/assign") || path.endsWith("/unassign")
                || path.endsWith("/open") || path.endsWith("/close")
                || path.endsWith("/handover") || path.endsWith("/revise")
                || path.endsWith("/adjust") || path.endsWith("/checkout")
                || path.endsWith("/refund") || path.endsWith("/pay")
                || path.endsWith("/bonus") || path.endsWith("/punch")
                || path.endsWith("/confirm") || path.endsWith("/correct")
                || path.endsWith("/auto-apply") || path.endsWith("/resolve")
                || path.endsWith("/device-code") || path.endsWith("/timezone")
                || path.endsWith("/badge-printed") || path.endsWith("/change-pin")
                || path.endsWith("/process-email") || path.endsWith("/add");
        mutation = mutation || path.endsWith("/receiving-barcode");
        mutation = mutation || path.endsWith("/resume") || path.endsWith("/change-target")
                || path.endsWith("/save-settings") || path.endsWith("/complete")
                || path.endsWith("/delete") || path.endsWith("/deactivate")
                || path.endsWith("/return") || path.endsWith("/void")
                || path.endsWith("/approve") || path.endsWith("/deny")
                || path.endsWith("/deliver") || path.endsWith("/production")
                || path.endsWith("/clock-in") || path.endsWith("/clock-out")
                || path.endsWith("/start") || path.endsWith("/end")
                || path.endsWith("/deposit") || path.endsWith("/withdrawal")
                || path.contains("/mutation");
        if (mutation) SessionDataCache.clear();
    }

    private static JsonObject responseData(HttpResponse<String> response) throws LanApiException {
        try {
            JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() >= 200 && response.statusCode() < 300 && envelope.get("success").getAsBoolean()) {
                return envelope.getAsJsonObject("data");
            }
            JsonObject error = envelope.getAsJsonObject("error");
            throw new LanApiException(error.get("code").getAsString(), error.get("message").getAsString(),
                    error.has("retryable") && error.get("retryable").getAsBoolean(),response.statusCode());
        } catch (LanApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new LanApiException("INVALID_SERVER_RESPONSE", "The SmartStock server returned an invalid response.", true,response.statusCode());
        }
    }

    private static HttpClient pinnedClient() throws Exception {
        HttpClient existing = cachedPinnedClient;
        if (existing != null) return existing;
        if (RemoteAdminPolicy.isRemoteAdminClient()) {
            synchronized (TRANSPORT_LOCK) {
                if (cachedPinnedClient == null) {
                    cachedPinnedClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
                }
                return cachedPinnedClient;
            }
        }
        String expected = fingerprint();
        if (expected == null) throw new LanApiException("SERVER_NOT_VERIFIED", "An administrator must pair this register once.", false);
        synchronized (TRANSPORT_LOCK) {
            if (cachedPinnedClient == null) {
                cachedPinnedClient = clientForTrustManager(new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws java.security.cert.CertificateException {
                        if (chain == null || chain.length == 0) throw new java.security.cert.CertificateException("Missing server certificate.");
                        try {
                            String actual = peerFingerprint(chain[0].getEncoded());
                            if (!LanSecurity.constantTimeEquals(expected, actual)) {
                                throw new java.security.cert.CertificateException("SmartStock server certificate changed.");
                            }
                        } catch (java.security.cert.CertificateException ex) { throw ex; }
                        catch (Exception ex) { throw new java.security.cert.CertificateException(ex); }
                    }
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                });
            }
            return cachedPinnedClient;
        }
    }

    private static HttpClient untrustedBootstrapClient() throws Exception {
        HttpClient existing = cachedBootstrapClient;
        if (existing != null) return existing;
        synchronized (TRANSPORT_LOCK) {
            if (cachedBootstrapClient == null) {
                cachedBootstrapClient = clientForTrustManager(new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                });
            }
            return cachedBootstrapClient;
        }
    }

    static void resetTransportForTests() {
        resetTransport(true, true);
        CONNECTION_LOSS_REPORTED.set(false);
        connectionLossHandler = () -> { };
    }

    static HttpClient bootstrapClientForTests() throws Exception {
        return untrustedBootstrapClient();
    }

    private static void resetTransport(boolean endpoint, boolean tokens) {
        synchronized (TRANSPORT_LOCK) {
            if (endpoint) cachedBaseUri = null;
            cachedPinnedClient = null;
            cachedBootstrapClient = null;
            cachedFingerprint = null;
            if (tokens) {
                cachedDeviceToken = null;
                cachedEmployeeSession = null;
            }
        }
        SessionDataCache.clear();
    }

    private static String fingerprint() {
        String value = cachedFingerprint;
        if (value == null) {
            value = SecureCredentialStore.read(DeviceCredentialService.LAN_API_FINGERPRINT_SECRET);
            cachedFingerprint = value;
        }
        return value;
    }

    private static String deviceToken() {
        String value = cachedDeviceToken;
        if (value == null) {
            value = SecureCredentialStore.read(DeviceCredentialService.LAN_API_TOKEN_SECRET);
            cachedDeviceToken = value;
        }
        return value;
    }

    private static String employeeSession() {
        String value = cachedEmployeeSession;
        if (value == null) {
            value = SecureCredentialStore.read(API_SESSION_SECRET);
            cachedEmployeeSession = value;
        }
        return value;
    }

    private static void saveEmployeeSession(String session, boolean persistent) throws Exception {
        long started = System.nanoTime();
        if (persistent) SecureCredentialStore.write(API_SESSION_SECRET, session);
        else SecureCredentialStore.delete(API_SESSION_SECRET);
        cachedEmployeeSession = session;
        SessionDataCache.clear();
        PerformanceDiagnostics.recordAlways("login", "local-session", started, true, -1);
    }

    private static HttpClient clientForTrustManager(X509TrustManager trustManager) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{trustManager}, new SecureRandom());
        SSLParameters parameters = new SSLParameters();
        // Certificate pinning owns server identity; generated certificates may not
        // contain every DHCP address by design.
        parameters.setEndpointIdentificationAlgorithm("");
        return HttpClient.newBuilder().sslContext(context).sslParameters(parameters)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }

    private static String peerFingerprint(byte[] certificate) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate));
    }

    private static String normalizePhrase(String phrase) {
        return phrase == null ? "" : phrase.trim().toUpperCase(Locale.ROOT);
    }

    private static int parsePort(String value, int fallback) {
        try {
            int port = Integer.parseInt(value);
            return port > 0 && port <= 65535 ? port : fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static boolean matchesPairingProof(String phrase, String fingerprint, String currentProof, String previousProof) {
        String expected = LanSecurity.hmacSha256(normalizePhrase(phrase), fingerprint == null ? "" : fingerprint);
        return LanSecurity.constantTimeEquals(expected, currentProof)
                || LanSecurity.constantTimeEquals(expected, previousProof);
    }

    private static String optionalString(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    private static void saveServerAssignedLocation(Integer locationId) throws Exception {
        DatabaseConfig config = DatabaseConfig.load();
        if (locationId == null || locationId <= 0 || locationId.equals(config.locationId())) return;
        if (config.mode() == DatabaseMode.CLIENT || config.mode() == DatabaseMode.REMOTE_ADMIN) {
            config.saveAssignedLocation(locationId);
        }
    }

    private record Probe(String certificateFingerprint, String pairingProof,
                         String previousPairingProof, Integer locationId, String companyName,
                         boolean localSchemaReady) { }
    public record PairingResult(String status, boolean employeeActionRequired) { }
    public record DiscoveredServer(String service, String host, int port,
                                   String environment, Integer locationId, String storeName, String storeCode,
                                   String computerName, String serverId,
                                   String certificateFingerprint, String pairingProof,
                                   String previousPairingProof) {
        public DiscoveredServer(String service, String host, int port,
                                String certificateFingerprint, String pairingProof,
                                String previousPairingProof) {
            this(service, host, port, null, null, null, null, null, null,
                    certificateFingerprint, pairingProof, previousPairingProof);
        }

        public DiscoveredServer(String service, String host, int port,
                                String environment, String storeName, String storeCode,
                                String computerName, String serverId, String certificateFingerprint,
                                String pairingProof, String previousPairingProof) {
            this(service, host, port, environment, null, storeName, storeCode, computerName,
                    serverId, certificateFingerprint, pairingProof, previousPairingProof);
        }

        @Override
        public String toString() {
            String store = storeName == null || storeName.isBlank() ? "Unassigned Store" : storeName;
            String code = storeCode == null || storeCode.isBlank() ? "no code" : storeCode;
            String computer = computerName == null || computerName.isBlank() ? host : computerName;
            String id = serverId == null || serverId.isBlank() ? "unknown" : serverId;
            String profile = "production".equalsIgnoreCase(environment)
                    ? "Production" : "Developer/Test";
            return store + " (" + code + ") — " + computer + " — "
                    + host + ":" + port + " — " + profile + " — ID " + id;
        }
    }
    public record ServiceHealth(boolean online, String certificateFingerprint, String companyName) { }
    public record RegisterTransfer(String transferId,String deviceId,Integer sourceLocationId,int destinationLocationId,String sourceStoreName,String destinationStoreName,String status,boolean emergency,String reason,String preparedAt,String expiresAt) { }
    public record LoginResult(String sessionToken, String expiresAt, User user, String[] permissions,
                              String deviceId, String supabaseAccessToken, String supabaseRefreshToken,
                              boolean persistentLoginAllowed, boolean autoLogoutEnabled,
                              int autoLogoutMinutes) { }
    public record SessionPolicy(boolean persistentLoginAllowed, boolean autoLogoutEnabled,
                                int autoLogoutMinutes) { }
    public record User(int userId, String username, String fullName, String email, String role,
                       int locationId, String locationName, String locationTimezone) { }
    public record ApprovalResult(String approvalToken, String expiresAt, int approverUserId, String approverName) { }
    public record BadgeStatus(boolean pinConfigured, boolean pinRequired) { }
    private record GroupSnapshot(String scope,List<ProductGroup> groups) { }
    private static volatile GroupSnapshot groupSnapshot=new GroupSnapshot("",List.of());
    private static String groupScope(){return String.valueOf(cachedBaseUri)+"|"+managers.SessionManager.getCurrentUserId()+"|"+managers.SessionManager.getCurrentLocationId();}
    public static List<ProductGroup> cachedProductGroups(){GroupSnapshot snapshot=groupSnapshot;return snapshot.scope().equals(groupScope())?snapshot.groups():List.of();}
    public record VariantInfo(String groupId,String groupName,List<String> optionNames,long revision,Map<String,String> options) { public String label(){return String.join(" · ",optionNames.stream().map(key->options.getOrDefault(key,"")).toList());} }
    public record VariantMember(int productId,java.util.Map<String,String> options,boolean active,String imageUrl,String name,int quantityOnHand,BigDecimal price) { }
    public record ProductGroup(String groupId,String name,List<String> optionNames,long revision,List<VariantMember> members,String barcode,List<String> additionalBarcodes) {
        public ProductGroup { barcode=barcode==null?"":barcode;additionalBarcodes=additionalBarcodes==null?List.of():List.copyOf(additionalBarcodes); }
        public ProductGroup(String groupId,String name,List<String> optionNames,long revision,List<VariantMember> members){this(groupId,name,optionNames,revision,members,"",List.of());}
    }
    public static List<ProductGroup> loadProductGroups() throws Exception {
        baseUri();String scope=groupScope();
        ProductGroup[] groups=GSON.fromJson(post("/v1/products/groups/list",new JsonObject(),true,true).getAsJsonArray("groups"),ProductGroup[].class);
        List<ProductGroup> result=groups==null?List.of():List.of(groups);
        if(scope.equals(groupScope()))groupSnapshot=new GroupSnapshot(scope,result);
        return result;
    }
    public static List<EditableProduct> loadVariantSetupItems(List<Integer> ids)throws Exception {
        JsonObject request=new JsonObject();request.add("productIds",GSON.toJsonTree(ids));
        EditableProduct[] products=GSON.fromJson(post("/v1/products/groups/items",request,true,true).getAsJsonArray("products"),EditableProduct[].class);
        return products==null?List.of():List.of(products);
    }
    public static JsonObject saveProductGroup(JsonObject request,String key) throws Exception {
        return post("/v1/products/groups/save",request,true,true,Map.of("Idempotency-Key",key));
    }
    public record CatalogProduct(int productId, String name, String size, String description, String sku,
                                 BigDecimal price, String productType, Integer categoryId,
                                 int quantityOnHand, String brandName, String imageUrl, String searchableText,
                                 VariantInfo variant, String color, String flavor, Integer itemTypeId, String itemTypeName) { }
    public record CatalogIdentifierLookup(String status, String normalizedIdentifier,
                                          List<CatalogProduct> products) {
        public CatalogIdentifierLookup {
            products = products == null ? List.of() : List.copyOf(products);
        }
    }
    public record CustomerAccount(int customerId, String accountNumber, String customerName,
                                  BigDecimal creditLimit, BigDecimal currentBalance,
                                  BigDecimal availableCredit, boolean business,
                                  String customerTypeName, String phone,boolean requireChargeAuthorization,
                                  boolean salesDiscountEnabled,BigDecimal salesDiscountPercent,
                                  String additionalPhone1, String additionalPhone2) {
        public CustomerAccount(int customerId, String accountNumber, String customerName,
                               BigDecimal creditLimit, BigDecimal currentBalance, BigDecimal availableCredit,
                               boolean business, String customerTypeName, String phone,
                               boolean requireChargeAuthorization, boolean salesDiscountEnabled,
                               BigDecimal salesDiscountPercent) {
            this(customerId, accountNumber, customerName, creditLimit, currentBalance, availableCredit,
                    business, customerTypeName, phone, requireChargeAuthorization, salesDiscountEnabled,
                    salesDiscountPercent, null, null);
        }
    }
    public record CashDrawerStatus(Long cashDrawerId, String drawerName, Long sessionId,
                                   boolean assigned, boolean activeSession) { }
    public record SalesSettings(boolean vatEnabled, boolean departmentVat, BigDecimal fixedVatRate,
                                 BigDecimal discountLimit, boolean roundToNearestTwenty,
                                 Integer miscProductId,List<DepartmentVatRate> departmentRates) { }
    public record DepartmentVatRate(int categoryId, BigDecimal ratePercent) { }
    public record HeldCartCreateRequest(String holdName, String paymentMethod, Integer customerId,
                                        BigDecimal saleDiscountPercent,
                                        String saleDiscountApprovalToken,
                                        String saleDiscountOverrideReason,
                                        List<HeldCartCreateLine> lines,boolean applyCustomerDiscount) { }
    public record HeldCartCreateLine(int productId, int quantity, BigDecimal unitPrice,
                                     BigDecimal discountPercent,
                                     String priceApprovalToken, String priceOverrideReason,
                                     String discountApprovalToken,
                                     String discountOverrideReason, String miscItemName, boolean miscItem) { }
    public record HeldCartCreated(int heldCartId, BigDecimal total, int itemCount) { }
    public record HeldCartSummary(int heldCartId, long createdAtEpochMillis, String holdName,
                                  String userName, String customerName, int itemCount, BigDecimal total) { }
    public record HeldCartPayload(int heldCartId, Integer customerId, String paymentMethod,
                                  BigDecimal saleDiscountPercent, List<HeldCartItem> items,boolean applyCustomerDiscount) { }
    public record HeldCartItem(int productId, String productName, String size, String description, String sku,
                               BigDecimal unitPrice, BigDecimal catalogPrice,
                               int quantity, BigDecimal discountPercent,
                               String productType, Integer categoryId, boolean miscItem,
                               String color, String flavor) { }
    public record SalesHistoryRow(String transactionType, int saleId, Long returnId, String receiptNumber,String returnReceiptNumber,
                                  long createdAtEpochMillis, String cashierName, String storeName, int itemCount,
                                  String paymentMethod, String paymentStatus, BigDecimal amountPaid,
                                  BigDecimal returnedAmount, BigDecimal discountAmount,
                                  BigDecimal totalAmount, BigDecimal netAmount,Integer sourceLocationId,
                                  long cacheRefreshedAtEpochMillis,String cacheStatus) { }
    public record SalesHistoryResult(List<SalesHistoryRow>transactions,List<CrossStoreStoreOption>stores,
                                     int currentLocationId) { }
    public record SaleHistoryDetails(int saleId, BigDecimal subtotalAmount, BigDecimal discountPercent,
                                     BigDecimal discountAmount, BigDecimal totalAmount,
                                     List<SaleHistoryItem> items, List<SaleHistoryReturn> returns,
                                     List<SaleHistoryReturnItem> returnItems,
                                     List<SaleHistoryAudit> overrideAudit,Integer sourceLocationId,String sourceStoreName,
                                     long cacheRefreshedAtEpochMillis,String cacheStatus,ChargeAuthorizationEvidence authorization) { }
    public record ChargeAuthorizationEvidence(String representativeName,String signaturePngBase64,String unsignedReason,
                                               long capturedAtEpochMillis,boolean imageExpired,String capturedByName,String deviceName) { }
    public record SaleHistoryItem(int productId, String productName, int quantity, int returnedQuantity,
                                  BigDecimal originalUnitPrice, BigDecimal discountPercent,
                                  BigDecimal discountAmount, BigDecimal unitPrice, BigDecimal lineTotal) { }
    public record SaleHistoryReturn(long returnId,String returnReceiptNumber,long createdAtEpochMillis, String userName,
                                    String refundMethod, BigDecimal refundAmount, String reason) { }
    public record SaleHistoryReturnItem(long returnId, int productId, String productName, int quantity,
                                        BigDecimal unitPrice, BigDecimal lineTotal) { }
    public record SaleHistoryAudit(long createdAtEpochMillis, String actionType, String actionScope,
                                   String fieldName, String oldValue, String newValue, BigDecimal amount,
                                   Integer quantity, String reason, String note, String userName,
                                   String deviceName) { }
    public record InventoryLookups(List<NamedId> departments,List<NamedId> vendors,List<String> itemTypes,
                                   List<String> brands,List<String> shelves) { }
    public record NamedId(int id,String name) { }
    public record LookupItem(String itemType,int itemId,String name,String description,String code,int quantityOnHand,
                             String itemTypeName,String brandName,BigDecimal price,String color,String flavor,String imageUrl,
                             String size,String barcode,String labelName) { }
    public record ReceivingBarcodeRequest(String itemType,int itemId,String barcode) { }
    public record ReceivingBarcodeResult(String itemType,int itemId,String barcode,String destination) { }
    public record InventoryRequest(String search,String stockFilter,String department,String productType,String itemType,String brand,
                                   String shelf,String storageShelf,boolean includeArchived) {
        public InventoryRequest(String search,String stockFilter,String department,String productType,String itemType,String brand,String shelf,String storageShelf) {
            this(search,stockFilter,department,productType,itemType,brand,shelf,storageShelf,false);
        }
    }
    public record InventoryResult(List<InventoryProduct> products,int totalProducts,int totalUnits,
                                  boolean canViewVendor,boolean canViewCostPrice,boolean canViewCreatedBy) { }
    public record InventoryCellUpdate(int productId,String field,String value,String expectedValue) { }
    public record InventoryProduct(int productId,String sku,String barcode,String name,String size,String description,String productType,
                                   String department,String itemType,String brand,String shelf,String storageShelf,
                                   String vendor,BigDecimal costPrice,BigDecimal price,int quantityOnHand,
                                   int reorderLevel,String createdBy,VariantInfo variant,String color,String flavor) { }
    public record InventoryDetails(Map<String,String> fields,List<InventoryActivity> activities,List<String> imageUrls) { }
    public record CrossStoreInventoryResult(List<CrossStoreStoreOption> stores,List<CrossStoreInventoryItem> items) { }
    public record CrossStoreStoreOption(int locationId,String name,String status,long refreshedAtEpochMillis) { }
    public record CrossStoreInventoryItem(int locationId,String storeName,int productId,String sku,String barcode,
                                          String productName,String size,String description,int quantityOnHand,
                                          int reorderLevel,long sourceUpdatedAtEpochMillis,
                                          long cacheRefreshedAtEpochMillis,String cacheStatus,String cacheError) { }
    public record InventoryActivity(long createdAtEpochMillis,String activityType,int quantity,String amount,
                                    String reference,String userName,String note) { }
    public record ReceivingHistoryRow(long movementId,String receiveId,long createdAtEpochMillis,String productName,
                                      String sku,String storeName,int changeQuantity,String receivedBy,String note) { }
    public record ReceiveInventoryRequest(String overrideApprovalToken,String overrideReason,List<ReceiveInventoryLine>lines) { }
    public record ReceiveInventoryLine(String itemType,int itemId,int countedStock,int quantity,String lossReason,String lossNotes,Integer expectedSystemStock) {
        public ReceiveInventoryLine(String type,int id,int counted,int qty){this(type,id,counted,qty,null,null,null);}
    }
    public record ReceiveInventoryResult(String receiveId,int lineCount) { }
    public record TransferLocation(int locationId,String name) { }
    public record TransferProduct(int productId,String sku,String name,int availableQuantity,String color,String flavor,String size,String description,TransferCustom custom,String imageUrl,BigDecimal price) {
        public TransferProduct(int id,String sku,String name,int available,String color,String flavor,String size,String description,TransferCustom custom,String imageUrl){this(id,sku,name,available,color,flavor,size,description,custom,imageUrl,null);}
        public TransferProduct(int id,String sku,String name,int available,String color,String flavor,String size,String description,TransferCustom custom){this(id,sku,name,available,color,flavor,size,description,custom,"");}
        public TransferProduct(int id,String sku,String name,int available,String color,String flavor,String size,String description){this(id,sku,name,available,color,flavor,size,description,null);}
        public TransferProduct(int productId,String sku,String name,int availableQuantity){this(productId,sku,name,availableQuantity,"","","","");}
        public String details(){
            java.util.List<String> parts=new java.util.ArrayList<>();
            if(color!=null&&!color.isBlank())parts.add("Color: "+color);
            if(flavor!=null&&!flavor.isBlank())parts.add("Flavor: "+flavor);
            if(size!=null&&!size.isBlank())parts.add("Size: "+size);
            if(description!=null&&!description.isBlank())parts.add(description);
            return String.join(" · ",parts);
        }
    }
    public record IncomingTransfer(long transferId,String fromStore,long createdAtEpochMillis,String sentBy,String note,
                                   int itemCount,int unitCount) { }
    public record OutgoingTransfer(long transferId,String toStore,long createdAtEpochMillis,String sentBy,String note,
                                   int itemCount,int unitCount,String status,int destinationLocationId) {
        public OutgoingTransfer(long id,String store,long created,String sender,String note,int items,int units,String status){this(id,store,created,sender,note,items,units,status,0);}
    }
    public record TransferDetailItem(int productId,String sku,String name,int quantity,Integer availableQuantity,TransferCustom custom) {
        public TransferDetailItem(int id,String sku,String name,int quantity,Integer available){this(id,sku,name,quantity,available,null);}
        public TransferDetailItem(int id,String sku,String name,int quantity){this(id,sku,name,quantity,null);}
    }
    public record CreateTransferRequest(int destinationLocationId,String note,List<TransferLine>lines) { }
    public record TransferCustom(long itemId,Long variantId) { }
    public record TransferLine(int productId,int quantity,TransferCustom custom) {
        public TransferLine(int productId,int quantity){this(productId,quantity,null);}
        public Object key(){return custom==null?productId:custom;}
        public boolean validIdentity(){
            return custom==null ? productId>0 : productId==0 && custom.itemId()>0
                    && (custom.variantId()==null || custom.variantId()>0);
        }
    }
    public record CreateTransferResult(long transferId,int lineCount) { }
    public record ReceiveTransferResult(long transferId,String receiveId,int lineCount) { }
    public record DepartmentListResult(List<DepartmentRecord> departments,boolean vatEditable) { }
    public record DepartmentRecord(int categoryId,String name,BigDecimal vatRatePercent,String description) { }
    public record DepartmentSaveRequest(Integer categoryId,String name,BigDecimal vatRatePercent,String description) { }
    public record SavedDepartment(int categoryId,String name) { }
    public record VendorRecord(int vendorId,String name,String contactName,String phone,String email,
                               String address,String notes,boolean active) { }
    public record VendorSaveRequest(Integer vendorId,String name,String contactName,String phone,String email,
                                    String address,String notes,boolean active) { }
    public record SavedVendor(int vendorId,String name) { }
    public record CustomerTypeRecord(int customerTypeId,String name,String description,boolean active,
                                     boolean autoPrintSaleReceipt,int customerCardTemplateSlot) { }
    public record CustomerTypeSaveRequest(Integer customerTypeId,String name,String description,boolean active,
                                          boolean autoPrintSaleReceipt,int customerCardTemplateSlot) { }
    public record SavedCustomerType(int customerTypeId,String name) { }
    public record EditableProduct(int productId,String name,String size,String sku,String barcode,String description,
                                  BigDecimal costPrice,BigDecimal price,String productType,int quantity,int reorderLevel,
                                  Integer categoryId,String categoryName,Integer vendorId,String vendorName,String imageUrl,
                                  String itemTypeName,String brandName,String shelfName,String storageShelfName,
                                  List<String> additionalBarcodes,boolean active,VariantInfo variant,String color,String flavor,
                                  List<String> additionalImageUrls) { }
    public record PriceTagCatalogItem(String itemType,String name,String variantName,String size,String color,String brand,String description,String code,
                                      BigDecimal price,BigDecimal quantity,long itemId) { }
    public record PriceTagSettings(String encodedTemplates,boolean showCompany,boolean showSku,boolean showBarcode,
                                   double widthInches,double heightInches) { }
    public record ProductSaveRequest(Integer productId,String name,String size,String sku,String barcode,String description,
                                     BigDecimal costPrice,BigDecimal price,String productType,Integer categoryId,Integer vendorId,
                                     String imageUrl,String itemTypeName,String brandName,String shelfName,String storageShelfName,
                                     List<String> additionalBarcodes,int quantity,int reorderLevel,Integer expectedQuantity,
                                     boolean adjustQuantity,String color,String flavor,List<String> additionalImageUrls) { }
    public record SavedProduct(int productId,String sku,int quantity) { }
    public record ProductLifecycleResult(int productId,String name,boolean active) { }
    public record NonRoundedPriceItem(int productId,String sku,String name,String size,
                                      BigDecimal currentPrice,BigDecimal suggestedPrice) { }
    public record PriceRoundingLine(int productId,BigDecimal expectedPrice,BigDecimal newPrice) { }
    public record PriceRoundingResult(int updatedCount) { }
    public record SyncStatusSnapshot(boolean cloudReachable,String message,long lastSuccessEpochMillis,
                                     int lastPushed,int pendingCount,int failedCount,int conflictCount,
                                     String lastError,boolean lockRunning,String lockOwner,
                                     long lockAcquiredEpochMillis,String serviceStatus,String serviceMessage,
                                     long serviceLastSeenEpochMillis,boolean serverWorkerStarted,
                                     int imagePendingUploads,int imageMissingLocal,int imageMissingCloud,
                                     int imageUnused,int imageFailedPurges,
                                     List<SyncConflict> conflicts,List<SyncAudit> audits,
                                     String transferMeasurementLabel,long transferTodayRequestBytes,long transferTodayResponseBytes,
                                     long transferBillingStartEpochMillis,long transferBillingRequestBytes,long transferBillingResponseBytes,
                                     long transferMeasuredSinceEpochMillis,List<CrossStoreRefreshStatus> crossStoreRefreshes) { }
    public record CrossStoreRefreshStatus(int locationId,String storeName,long sourceCompletedEpochMillis,
                                         long lastCheckedEpochMillis,long nextRefreshEpochMillis,String lastError) { }
    public record SyncConflict(long conflictId,String eventType,String conflictType,String status,
                               long createdAtEpochMillis) { }
    public record SyncAudit(long createdAtEpochMillis,String actionType,String tableName,
                            String localIdBefore,String localIdAfter,String cloudId,String matchKey,
                            String status,String details) { }
    public record WorkstationSettings(String deviceCode,String storeCode,int nextSequence,
                                      String nextReceiptPreview,int nextReceiveSequence,
                                      String nextReceivePreview,String timezone) { }
    public record CustomerAccountRecord(int customerId,String accountNumber,String name,String phone,String email,
                                        BigDecimal creditLimit,BigDecimal currentBalance,BigDecimal availableCredit,
                                        BigDecimal customOrderDue,BigDecimal totalDue,
                                        boolean business,boolean active,String accountNotes,Integer customerTypeId,
                                        String customerTypeName,int customerCardTemplateSlot,Integer customerSince,
                                        String customerPhotoUrl,java.time.LocalDate customerCardIssuedOn,java.time.LocalDate customerCardExpiresOn,
                                        boolean whatsappOptIn,String whatsappConsentPhone,boolean requireChargeAuthorization,
                                        boolean salesDiscountEnabled,BigDecimal salesDiscountPercent,
                                        boolean invoiceDiscountEnabled,BigDecimal invoiceDiscountPercent,
                                        boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent,boolean customOrderDepositExempt,BigDecimal minutesDue,BigDecimal accountCreditAvailable,String additionalPhone1,String additionalPhone2,String phoneLabel,String additionalPhone1Label,String additionalPhone2Label,boolean creditOnHold) { }
    public record CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,
                                             String phone,String email,BigDecimal creditLimit,
                                             boolean active,String accountNotes,Integer customerSince,String customerPhotoUrl,boolean whatsappOptIn,
                                             boolean requireChargeAuthorization,boolean salesDiscountEnabled,BigDecimal salesDiscountPercent,
                                             boolean invoiceDiscountEnabled,BigDecimal invoiceDiscountPercent,
                                             boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent,Boolean customOrderDepositExempt,String additionalPhone1,String additionalPhone2,String phoneLabel,String additionalPhone1Label,String additionalPhone2Label) {
 public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,String phone,String email,BigDecimal creditLimit,boolean active,String accountNotes,Integer customerSince,String customerPhotoUrl,boolean whatsappOptIn,boolean requireChargeAuthorization,boolean salesDiscountEnabled,BigDecimal salesDiscountPercent,boolean invoiceDiscountEnabled,BigDecimal invoiceDiscountPercent,boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent,Boolean customOrderDepositExempt){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,whatsappOptIn,requireChargeAuthorization,salesDiscountEnabled,salesDiscountPercent,invoiceDiscountEnabled,invoiceDiscountPercent,customOrderDiscountEnabled,customOrderDiscountPercent,customOrderDepositExempt,null,null,null,null,null);}
 public CustomerAccountSaveRequest withAdditionalPhones(String first,String second){return new CustomerAccountSaveRequest(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,whatsappOptIn,requireChargeAuthorization,salesDiscountEnabled,salesDiscountPercent,invoiceDiscountEnabled,invoiceDiscountPercent,customOrderDiscountEnabled,customOrderDiscountPercent,customOrderDepositExempt,first,second,phoneLabel,additionalPhone1Label,additionalPhone2Label);}
 public CustomerAccountSaveRequest withPhoneLabels(String main,String first,String second){return new CustomerAccountSaveRequest(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,whatsappOptIn,requireChargeAuthorization,salesDiscountEnabled,salesDiscountPercent,invoiceDiscountEnabled,invoiceDiscountPercent,customOrderDiscountEnabled,customOrderDiscountPercent,customOrderDepositExempt,additionalPhone1,additionalPhone2,main,first,second);}
        public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,String phone,String email,BigDecimal creditLimit,boolean active,String accountNotes,Integer customerSince,String customerPhotoUrl,boolean whatsappOptIn,boolean requireChargeAuthorization,boolean salesDiscountEnabled,BigDecimal salesDiscountPercent,boolean invoiceDiscountEnabled,BigDecimal invoiceDiscountPercent,boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,whatsappOptIn,requireChargeAuthorization,salesDiscountEnabled,salesDiscountPercent,invoiceDiscountEnabled,invoiceDiscountPercent,customOrderDiscountEnabled,customOrderDiscountPercent,null);}
        public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,String phone,String email,BigDecimal creditLimit,boolean active,String accountNotes,Integer customerSince,String customerPhotoUrl,boolean whatsappOptIn,boolean requireChargeAuthorization){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,whatsappOptIn,requireChargeAuthorization,false,BigDecimal.ZERO,false,BigDecimal.ZERO,false,BigDecimal.ZERO);}
        public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,String phone,String email,BigDecimal creditLimit,boolean active,String accountNotes,Integer customerSince,String customerPhotoUrl,boolean whatsappOptIn){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,whatsappOptIn,false);}
        public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,String phone,String email,BigDecimal creditLimit,boolean active,String accountNotes,Integer customerSince,String customerPhotoUrl){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,customerPhotoUrl,false,false);}
        public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,
                                          String phone,String email,BigDecimal creditLimit,
                                          boolean active,String accountNotes){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,null,null,false,false);}
        public CustomerAccountSaveRequest(Integer customerId,String accountNumber,String name,Integer customerTypeId,String phone,String email,BigDecimal creditLimit,boolean active,String accountNotes,Integer customerSince){this(customerId,accountNumber,name,customerTypeId,phone,email,creditLimit,active,accountNotes,customerSince,null,false,false);}
    }
    public record CustomerCardDates(java.time.LocalDate issuedOn,java.time.LocalDate expiresOn) { }
    public record SavedCustomerAccount(int customerId,String accountNumber) { }
    public record CustomerAccountAdjustmentRequest(int customerId,BigDecimal amount,String action,String paymentMethod,String paymentReference,
                                                   List<CustomerPaymentAllocationRequest> allocations,String description) {
        public CustomerAccountAdjustmentRequest(int customerId,BigDecimal amount,String action,String paymentMethod,String paymentReference,List<CustomerPaymentAllocationRequest> allocations){this(customerId,amount,action,paymentMethod,paymentReference,allocations,null);}
    }
    public record CustomerPaymentAllocationRequest(String documentType,Long documentId,BigDecimal amount) { }
    public record StatementItem(String name,int quantity,BigDecimal amount,int returnedQty,BigDecimal refunded) { }
    public record CustomerOpenBalance(String documentType,Long documentId,String documentNumber,long createdAtEpochMillis,
                                      BigDecimal total,BigDecimal paid,BigDecimal balanceDue,boolean delivered,List<StatementItem> items) {
        public CustomerOpenBalance {
            items=items==null?List.of():List.copyOf(items);
        }
        public CustomerOpenBalance(String documentType,Long documentId,String documentNumber,long createdAtEpochMillis,
                                   BigDecimal total,BigDecimal paid,BigDecimal balanceDue,boolean delivered) {
            this(documentType,documentId,documentNumber,createdAtEpochMillis,total,paid,balanceDue,delivered,List.of());
        }
        public CustomerOpenBalance(String documentType,Long documentId,String documentNumber,long createdAtEpochMillis,
                                   BigDecimal total,BigDecimal paid,BigDecimal balanceDue) {
            this(documentType,documentId,documentNumber,createdAtEpochMillis,total,paid,balanceDue,false);
        }
    }
    public record CustomerAccountAdjustmentResult(long transactionId,String paymentId,BigDecimal balanceAfter) { }
    public record CustomerTransactionResult(List<CustomerTransactionRecord> transactions,int count,
                                            BigDecimal totalCharges,BigDecimal totalPayments) { }
    public record CustomerTransactionRecord(String eventId,Long transactionId,String paymentId,long createdAtEpochMillis,
                                            Integer locationId,String storeName,String userName,String deviceName,String cashDrawerName,
                                            String transactionType,String documentType,Long documentId,String documentNumber,
                                            String paymentMethod,String paymentReference,Integer saleId,Long customOrderId,Long invoiceId,
                                            Long quotationId,BigDecimal amount,String note,String paymentStatus,String documentStatus,
                                            BigDecimal chargeTotal,boolean remote,ChargeAuthorizationEvidence authorization) { }
    public record CustomerPaymentResult(List<CustomerPaymentRecord> payments,int paymentCount,int rowCount,
                                        BigDecimal totalPayments,BigDecimal totalApplied) { }
    public record CustomerPaymentRecord(String paymentId,long transactionId,long paymentDateEpochMillis,String userName,
                                        String paymentMethod,String paymentReference,String deviceName,String cashDrawerName,
                                        BigDecimal paymentAmount,String target,BigDecimal appliedAmount,BigDecimal chargeTotal,
                                        BigDecimal chargePaid,String paymentStatus,long chargeDateEpochMillis) { }
    public record AccountPaymentReceiptPayload(long transactionId,Integer locationId,String paymentId,long paymentTimeEpochMillis,
                                               String storeName,String userName,String customerName,String accountNumber,
                                               String customerEmail,String paymentMethod,String paymentReference,String deviceName,
                                               String cashDrawerName,BigDecimal paymentAmount,BigDecimal accountBalanceAfter,
                                               List<AccountPaymentAllocation> allocations) { }
    public record AccountPaymentAllocation(String targetLabel,BigDecimal appliedAmount,BigDecimal chargeTotal,
                                           BigDecimal chargePaid,String paymentStatus,long chargeDateEpochMillis) { }
    public record ChangeBasketState(String storeName,BigDecimal targetAmount,ChangeBasketUpdate latestUpdate) { }
    public record ChangeBasketUpdate(long updateId,String updatedAt,String updatedByName,String deviceName,
                                     BigDecimal targetAmount,BigDecimal countedAmount,BigDecimal variance,
                                     Map<Integer,Integer> denominationCounts,String notes) { }
    public record ChangeBasketHistory(List<ChangeBasketUpdate> updates,boolean hasMore) { }
    public static ChangeBasketHistory loadChangeBasketHistory(int offset)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("offset",offset);
        return GSON.fromJson(post("/v1/cash/change-basket/history",body,true,true),ChangeBasketHistory.class);
    }
    public record CashDrawerRegisterState(Long drawerId,String drawerName,CashDrawerSession session,BigDecimal expectedCash,Map<Integer,Integer>floatMix,CashDrawerHandover pendingHandover,OverseasCashService.DrawerCash overseasCash) {
 public CashDrawerRegisterState(Long id,String name,CashDrawerSession session,BigDecimal expected,Map<Integer,Integer>mix,CashDrawerHandover handover){this(id,name,session,expected,mix,handover,null);}
 }
    public record CashDrawerCloseResult(CashDrawerSession session,List<String>handlers,BigDecimal returnedAmount) { }
    public record CashDrawerReprint(CashDrawerSession session,List<String> handlers,BigDecimal returnedAmount,
                                    BigDecimal floatCash,BigDecimal cashInHand,Map<String,Integer> denominationCounts,
                                    Map<String,Integer> floatCounts,boolean savedBreakdown) { }
    public static List<CashDrawerSession> loadSubmittedDrawers(String date)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("date",date);
        CashDrawerSession[] sessions=GSON.fromJson(post("/v1/cash/drawer/reprint",body,true,true).get("sessions"),CashDrawerSession[].class);
        return sessions==null?List.of():List.of(sessions);
    }
    public static CashDrawerReprint loadDrawerCloseReceipt(String date,long sessionId)throws Exception {
        JsonObject body=new JsonObject();body.addProperty("date",date);body.addProperty("sessionId",sessionId);
        return GSON.fromJson(post("/v1/cash/drawer/reprint",body,true,true),CashDrawerReprint.class);
    }
    public record DrawerDraftRequest(long sessionId,int expectedRevision,String eventType,Map<String,Integer>denominationCounts,Map<String,Integer>floatCounts,BigDecimal countedCash,BigDecimal floatTotal,BigDecimal cashInHand,boolean complete,String reason,Map<String,Integer> overseasDenominationCounts) { }
    public record DrawerCountDraft(long sessionId,int revisionNo,String eventType,Map<String,Integer>denominationCounts,Map<String,Integer>floatCounts,BigDecimal countedCash,BigDecimal floatTotal,BigDecimal cashInHand,BigDecimal expectedCash,boolean complete,String reason,String changedByName,String deviceName,String createdAt,Map<String,Integer> overseasDenominationCounts) { }
    public record DrawerCountEvent(int revision,String eventType,Map<String,Integer>denominationCounts,Map<String,Integer>floatCounts,BigDecimal countedCash,BigDecimal floatTotal,BigDecimal cashInHand,BigDecimal expectedCash,boolean complete,String reason,String changedByName,String deviceName,String createdAt,
                                   Map<String,Integer> overseasDenominationCounts, BigDecimal overseasExpected,
                                   BigDecimal overseasCounted, String overseasReason) { }
    public record CashDrawerAdminState(List<CashDrawerService.StoreOption>stores,List<CashDrawerService.DeviceOption>devices,
                                       List<CashDrawer>drawers,List<CashDrawerAssignment>assignments,BigDecimal changeBasketTarget) { }
    public record CashDrawerSaveRequest(Long drawerId,int locationId,String drawerName,String description,BigDecimal startingCashAmount,
                                        Map<Integer,Integer>floatMix,boolean active,boolean handlesOverseasCash) {
 public CashDrawerSaveRequest(Long id,int location,String name,String description,BigDecimal starting,Map<Integer,Integer>mix,boolean active){this(id,location,name,description,starting,mix,active,false);}
 }
    public record DeviceAdminUpdate(String action,String deviceId,boolean approved,
                                    boolean persistentLoginAllowed,boolean autoLogoutEnabled,
                                    int autoLogoutMinutes,boolean allowSales,boolean allowOrders,
                                    String notes,String deviceName,String receiptCode,Boolean allowStudio,Boolean autoLaunchEnabled) {
        public DeviceAdminUpdate(String action,String deviceId,boolean approved,boolean persistentLoginAllowed,boolean autoLogoutEnabled,int autoLogoutMinutes,boolean allowSales,boolean allowOrders,String notes,String deviceName,String receiptCode) {
            this(action,deviceId,approved,persistentLoginAllowed,autoLogoutEnabled,autoLogoutMinutes,allowSales,allowOrders,notes,deviceName,receiptCode,null,null);
        }
    }
    public record SchedulerBrowserDevice(String deviceId,String deviceName,String employeeName,String username,
                                         boolean staySignedIn,String expiresAt,String createdAt,String lastSeenAt,boolean revoked) { }
    public record ServerAdminState(List<ServerRecord> servers,List<ServerEvent> events,String currentServerInstanceId,String localRole) { }
    public record ServerRecord(String serverInstanceId,int locationId,String installationId,String displayName,
                               String hostname,String appVersion,String certificateFingerprint,String endpointHost,
                               int endpointPort,String role,long generation,String health,String lastHeartbeatAt,
                               String lastSyncAt,String lastMaterializationAt,Long materializedRowCount,
                               String recoveryValidatedAt,String recoveryMaterializationAt,
                               String recoveryNetworkCheckedAt,
                               String statusMessage,String replacedByServerInstanceId,String createdAt,String retiredAt) { }
    public record ServerAdminUpdate(String action,String serverInstanceId,String targetServerInstanceId,
                                    String displayName,String idempotencyKey,boolean warningAcknowledged) { }
    public record ServerEvent(String eventType,String serverInstanceId,String handoffId,
                              String actorName,String details,String createdAt) { }
    public record DeviceSecurityStatus(boolean healthy,boolean tls,String credentialStore,int pendingCredentials,int issuedCredentials,
                                       int claimedCredentials,int blockedDevices,int broadAuthenticatedPolicies,int exposedTablesWithoutRls,
                                       int publicSecurityDefiners,long latestAuditEpochMillis,long latestBackupEpochMillis,String pairingPhrase,
                                       String lanCertificateFingerprint,List<String>warnings) { }
    public record LocationRecord(Integer locationId,String name,String storeCode,String address,String addressLine1,String addressLine2,String addressLine3,
                                 String phoneLine1,String phoneLine2,String emailLine1,String emailLine2,String senderEmail,String senderName,String bccEmail,
                                 String balanceSheetEmail,boolean emailReceipts,boolean emailOrders,boolean emailQuotes,boolean emailInvoices,boolean emailDelivery,String timezone,Double walletLatitude,Double walletLongitude) { }
    public record EmailProcessingResult(int processed,long sent,long failed,long skipped) { }
    public record GmailClientStatus(boolean configured,String clientIdHint) { }
    public record GmailConnectionStatus(String senderEmail,String status,String message,int requeued) { }
    public record GmailAuthorizationStart(String state,String authorizationUrl,String expiresAt) { }
    public record GmailTestResult(String senderEmail,String recipientEmail,String messageId,String category) { }
    public record TimeClockPunchState(boolean requiresOverride,boolean requesterCanOverride) { }
    public record ScheduleMutation(Integer locationId,java.time.LocalDate date,Integer userId,UUID shiftId,java.time.LocalTime lunchStart,java.time.LocalDate endDate,String name,List<UUID>shiftIds,Boolean active,Integer lunchDurationMinutes) {
        public ScheduleMutation(Integer locationId,java.time.LocalDate date,Integer userId,UUID shiftId,java.time.LocalTime lunchStart,java.time.LocalDate endDate,String name,List<UUID>shiftIds,Boolean active) {
            this(locationId,date,userId,shiftId,lunchStart,endDate,name,shiftIds,active,null);
        }
    }
    private record ScheduleDay(java.time.LocalDate date,List<EmployeeScheduleService.Assignment>assignments) { }
    public record PermissionRecord(String key,String label,String group,String subgroup,String description) { }
    public record RoleRecord(int roleId,String name,String description) { public RoleRecord(int roleId,String name){this(roleId,name,"");} }
    public record RoleAdminState(List<RoleRecord>roles,List<PermissionRecord>permissions,List<PermissionRecord>mobilePermissions,boolean mobileAvailable) { }
    public record RolePermissionSelection(List<String>permissionKeys,List<String>mobilePermissionKeys) { }
    public record MaintenancePart(Integer partId,String name,String partNumber,String category,BigDecimal quantity,BigDecimal reorderPoint,
                                  BigDecimal reorderQuantity,BigDecimal unitCost,String vendor,String binLocation,boolean active,String notes) { }
    public record OrderReport(List<OrderReportRow>rows,int payments,BigDecimal collected,BigDecimal total,BigDecimal balance,BigDecimal cash,BigDecimal card,BigDecimal cheque,BigDecimal mmg,BigDecimal account,BigDecimal returns) { }
    public record OrderReportRow(long paymentId,String orderNumber,java.time.LocalDateTime time,String customer,String employee,String device,String drawer,String method,BigDecimal amount,BigDecimal total,BigDecimal balance,String status) { }
    public record InvoiceReport(List<InvoiceReportRow>rows,int count,int open,int delivered,BigDecimal total,BigDecimal paid,BigDecimal balance,BigDecimal cash,BigDecimal card,BigDecimal cheque,BigDecimal mmg) { }
    public record InvoiceReportRow(long invoiceId,String invoiceNumber,java.time.LocalDate invoiceDate,String customer,String status,String paymentStatus,BigDecimal total,BigDecimal paid,BigDecimal balance,String creator,String device,String drawer) { }
    public record CheckoutRequest(String paymentMethod, String paymentReference, Integer customerId,
                                  BigDecimal saleDiscountPercent, BigDecimal cashCollected,
                                  String saleDiscountApprovalToken, String saleDiscountOverrideReason,
                                  List<CheckoutLine> lines,ChargeAuthorization authorization,boolean applyCustomerDiscount,long loyaltyPoints) {
        public CheckoutRequest(String paymentMethod,String paymentReference,Integer customerId,BigDecimal saleDiscountPercent,BigDecimal cashCollected,String saleDiscountApprovalToken,String saleDiscountOverrideReason,List<CheckoutLine> lines,ChargeAuthorization authorization,boolean applyCustomerDiscount){this(paymentMethod,paymentReference,customerId,saleDiscountPercent,cashCollected,saleDiscountApprovalToken,saleDiscountOverrideReason,lines,authorization,applyCustomerDiscount,0);}
        public CheckoutRequest(String paymentMethod,String paymentReference,Integer customerId,BigDecimal saleDiscountPercent,
                               BigDecimal cashCollected,String saleDiscountApprovalToken,String saleDiscountOverrideReason,List<CheckoutLine>lines){
            this(paymentMethod,paymentReference,customerId,saleDiscountPercent,cashCollected,saleDiscountApprovalToken,saleDiscountOverrideReason,lines,null,true);
        }
        public CheckoutRequest(String paymentMethod,String paymentReference,Integer customerId,BigDecimal saleDiscountPercent,BigDecimal cashCollected,String saleDiscountApprovalToken,String saleDiscountOverrideReason,List<CheckoutLine>lines,ChargeAuthorization authorization){this(paymentMethod,paymentReference,customerId,saleDiscountPercent,cashCollected,saleDiscountApprovalToken,saleDiscountOverrideReason,lines,authorization,true);}
    }
    public record ChargeAuthorization(String representativeName,String signaturePngBase64,String unsignedReason) { }
    public record CheckoutLine(int productId, int quantity, BigDecimal unitPrice, BigDecimal discountPercent,
                               String priceApprovalToken, String priceOverrideReason,
                               String discountApprovalToken, String discountOverrideReason,
                               String miscItemName, boolean miscItem) { }
    public record CheckoutResult(int saleId, String receiptNumber, BigDecimal total,
                                 BigDecimal cashCollected, BigDecimal changeDue,
                                 String cashDrawerName, boolean autoPrintSaleReceipt) { }
    public record SaleSearchResult(int saleId, String receiptNumber, long createdAtEpochMillis,
                                   BigDecimal totalAmount, String cashierName, String deviceId,
                                   Integer sourceLocationId,String storeName,long cacheRefreshedAtEpochMillis,String cacheStatus) { }
    public record ReturnSaleDetails(int saleId, String receiptNumber, Integer customerId,
                                    String paymentMethod, String paymentStatus,
                                    BigDecimal totalAmount, BigDecimal returnedAmount,
                                    BigDecimal returnApprovalLimit, boolean requesterCanOverride,
                                    List<ReturnSaleLine> items,Integer sourceLocationId) { }
    public record ReturnSaleLine(int saleItemId, int productId, String sku, String productName,
                                 String productType, int soldQuantity, int returnedQuantity,
                                 int availableQuantity, BigDecimal unitPrice) { }
    public record RefundRequest(UUID requestId,Integer sourceLocationId,int saleId,String refundMethod,String reason,
                                String approvalToken,String approvalReason,List<RefundLine>lines) {
        public RefundRequest(int saleId,String refundMethod,String reason,String approvalToken,String approvalReason,List<RefundLine>lines){
            this(null,null,saleId,refundMethod,reason,approvalToken,approvalReason,lines);
        }
    }
    public record MobileItemWebStatus(boolean enabled,boolean running,boolean uiRunning,boolean apiRunning,int uiPort,int apiPort,String url,String activationUrl,String activationExpiresAt){}
    public record MobileItemPhotoHandoff(String handoffId,String url,String expiresAt,String targetName){}
    public record MobileItemPhotoHandoffStatus(String handoffId,String targetName,String expiresAt,boolean uploaded,boolean expired,String reference){}
    public record SchedulerWebStatus(boolean enabled,boolean running,int port,String url,String changedAt){}
    public record RefundLine(int saleItemId,int quantity,String disposition,Integer destinationLocationId,String dispositionReason) {
        public RefundLine(int saleItemId,int quantity){this(saleItemId,quantity,null,null,null);}
    }
    public record RefundResult(long returnId, String returnReceiptNumber, int saleId, BigDecimal refundAmount,
                               String refundMethod, boolean approvalRequired,
                               String approvedByName,String requestId,Integer sourceLocationId,String status) { }
    private record ReceiptPayload(int saleId,String receiptNumber,long saleTimeEpochMillis,String storeName,
                                  String cashierName,String customerName,String accountNumber,String paymentMethod,
                                  String paymentStatus,String deviceId,BigDecimal subtotalAmount,BigDecimal discountPercent,
                                  BigDecimal discountAmount,BigDecimal vatAmount,BigDecimal vatRatePercent,String vatMode,
                                  BigDecimal totalAmount,BigDecimal amountPaid,BigDecimal returnedAmount,
                                  List<ReceiptItemPayload> items,String representativeName,BigDecimal accountBalance,String loyaltySummary,String taskPaymentSummary) { }
    private record ReceiptItemPayload(String name,String sku,int quantity,BigDecimal originalUnitPrice,
                                      BigDecimal finalUnitPrice,BigDecimal discountPercent,BigDecimal lineTotal) { }

    public record RemoteStore(int locationId, String name, String timezone, String status,
                              long lastSyncEpochMillis) {
        @Override public String toString() { return name; }
    }
    public record RemoteCommand(String commandId, String operation, String status, String details,
                                long createdAtEpochMillis, long appliedAtEpochMillis) { }

    public static final class LanApiException extends Exception {
        private final String code;
        private final boolean retryable;
        private final int statusCode;
        public LanApiException(String code, String message, boolean retryable) {
            this(code,message,retryable,0);
        }
        public LanApiException(String code,String message,boolean retryable,int statusCode){
            super(message);this.code=code;this.retryable=retryable;this.statusCode=statusCode;
        }
        public String code() { return code; }
        public boolean retryable() { return retryable; }
        public int statusCode() { return statusCode; }
    }
    public record ImageAssetState(List<ImageAssetRecord>assets,ImageAssetCounts counts,OneDriveSetup oneDriveSetup) { }
    public record ImageAssetRecord(String assetId,String category,String filename,long byteSize,String lifecycleStatus,
                                   String localStatus,String cloudStatus,long createdAtEpochMillis,long updatedAtEpochMillis,
                                   long unusedSinceEpochMillis,String lastError,int referenceCount,String cloudProvider,
                                   String migrationStatus,String remotePath,long cloudVerifiedAtEpochMillis) { }
    public record ImageAssetCounts(int pendingUploads,int missingLocal,int missingCloud,int unused,int failedPurges,
                                   boolean cloudCredentialConfigured,boolean oneDriveConfigured,String oneDrivePhase,
                                   int migrationPending,boolean oneDriveReady) { }
    public record OneDriveSetup(String tenantId,String clientId,String driveId,boolean localCertificateConfigured) { }
    public record OneDriveCertificate(String certificatePem,String thumbprint,long expiresAtEpochMillis) { }
}
