package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import data.DatabaseConfig;
import data.DatabaseMode;
import data.EnvironmentProfile;
import utils.SecureCredentialStore;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

/** Live store key requests between explicitly trusted store servers. */
public final class StoreKeyPeer {
    static final String PATH = "/v1/store-keys/peer";
    static final String ORIGIN_HEADER = "X-Store-Key-Origin";
    static final String TIME_HEADER = "X-Store-Key-Time";
    static final String SIGNATURE_HEADER = "X-Store-Key-Signature";
    static final int RELAY_PORT = 8451;

    private StoreKeyPeer() { }

    /**
     * Run from a terminal under the same OS account and profile as the store server.
     * The shared key is entered at a masked prompt and saved to the OS credential store.
     */
    public static void main(String[] args) {
        try {
            configure(args);
        } catch (Exception e) {
            System.err.println(e instanceof IllegalArgumentException || e instanceof IllegalStateException
                    ? e.getMessage() : "Could not save Store Keys settings in the server credential store.");
            System.exit(1);
        }
    }

    private static void configure(String[] args) throws IOException {
        boolean outbound = args.length >= 3 && args.length <= 4 && "outbound".equals(args[0]);
        boolean inbound = args.length == 2 && "inbound".equals(args[0]);
        if (!outbound && !inbound)
            throw new IllegalArgumentException("Usage: outbound <target-store-id> <https-origin> [certificate-sha256] or inbound <origin-store-id>");
        int peer;
        try {
            peer = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a numeric store location ID.");
        }
        DatabaseConfig config = DatabaseConfig.load();
        if (config.mode() != DatabaseMode.SERVER || config.locationId() == null)
            throw new IllegalStateException("Run setup under the store server account and its assigned SmartStock profile.");
        if (peer <= 0 || peer == config.locationId())
            throw new IllegalArgumentException("Enter the location ID of the other store.");
        String url = outbound ? args[2] : null;
        String pin = args.length == 4 ? fingerprint(args[3]) : null;
        if (outbound) endpoint(url);

        var console = System.console();
        if (console == null) throw new IllegalStateException("Open a terminal with an interactive password prompt.");
        char[] input = console.readPassword("Shared Store Keys secret for this direction: ");
        if (input == null) throw new IllegalStateException("No shared secret entered.");
        try {
            String secret = new String(input);
            if (!validSecret(secret)) throw new IllegalArgumentException("Enter a shared secret of at least 32 characters.");
            if (outbound) {
                JsonObject saved = new JsonObject();
                saved.addProperty("url", url);
                saved.addProperty("key", secret);
                if (pin != null) saved.addProperty("sha256", pin);
                SecureCredentialStore.write(credentialName("outbound-" + peer), saved.toString());
            } else {
                JsonObject saved = inboundKeys();
                saved.addProperty(Integer.toString(peer), secret);
                SecureCredentialStore.write(credentialName("inbound"), saved.toString());
            }
        } finally {
            Arrays.fill(input, '\0');
        }
        System.out.println("Store Keys settings saved for " + EnvironmentProfile.active().id()
                + " store " + config.locationId() + ". Restart the SmartStock server service to load them.");
    }

    private static String credentialName(String setting) {
        return EnvironmentProfile.active().secretKey("store-keys-" + setting);
    }

    static String relayCredentialName() {
        return credentialName("managed-relay");
    }

    private static JsonObject inboundKeys() {
        String saved = SecureCredentialStore.read(credentialName("inbound"));
        if (saved == null) return new JsonObject();
        var json = JsonParser.parseString(saved);
        if (!json.isJsonObject()) throw new IllegalStateException("Saved inbound Store Keys settings are invalid.");
        return json.getAsJsonObject();
    }

    private record Route(String url, String key, String sha256) { }

    private static Route route(int target) throws Failure {
        String prefix = "SMARTSTOCK_STORE_KEYS_STORE_" + target;
        String url = System.getenv(prefix + "_URL");
        String secret = System.getenv(prefix + "_KEY");
        String pin = System.getenv(prefix + "_SHA256");
        if (url != null || secret != null || pin != null) return new Route(url, secret, pin);
        String saved = SecureCredentialStore.read(credentialName("outbound-" + target));
        if (saved == null) return null;
        try {
            JsonObject json = JsonParser.parseString(saved).getAsJsonObject();
            return new Route(json.get("url").getAsString(), json.get("key").getAsString(),
                    json.has("sha256") ? json.get("sha256").getAsString() : null);
        } catch (RuntimeException e) {
            throw invalidRoute();
        }
    }

    static JsonObject call(int origin, int target, JsonObject request) throws Exception {
        Route route = route(target);
        if (route == null && EnvironmentProfile.active() == EnvironmentProfile.PRODUCTION) {
            try {
                return responseData(StoreNetworkProvisioning.relayStoreKeys(target, request));
            } catch (Failure e) {
                throw e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (Exception e) {
                throw new Failure(503, "KEY_ROUTE_NOT_READY",
                        "Automatic Store Keys routing is unavailable. Check that both store servers are updated, registered, and online.", true);
            }
        }
        if (route == null || route.url() == null || route.url().isBlank() || !validSecret(route.key())) {
            throw new Failure(503, "KEY_STORE_ROUTE_REQUIRED",
                    "This server has no Store Keys connection to store " + target
                            + ". Ask your SmartStock administrator to configure the server-to-server route.", false);
        }
        HttpClient client;
        URI address;
        try {
            address = endpoint(route.url());
            client = client(route.sha256());
        } catch (IllegalArgumentException e) {
            throw invalidRoute();
        }
        String content = request.toString();
        String time = Long.toString(Instant.now().getEpochSecond());
        HttpRequest outbound = HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .header(ORIGIN_HEADER, Integer.toString(origin)).header(TIME_HEADER, time)
                .header(SIGNATURE_HEADER, signature(route.key(), origin, time, content))
                .POST(HttpRequest.BodyPublishers.ofString(content)).build();
        try {
            HttpResponse<String> response = client.send(outbound, HttpResponse.BodyHandlers.ofString());
            return responseData(response);
        } catch (IOException | RuntimeException e) {
            throw unavailable();
        }
    }

    private static JsonObject responseData(HttpResponse<String> response) throws Failure {
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        if (response.statusCode() == 200 && envelope.has("data")) return envelope.getAsJsonObject("data");
        if (envelope.has("error") && envelope.get("error").isJsonObject()) {
            JsonObject error = envelope.getAsJsonObject("error");
            throw new Failure(response.statusCode(), error.get("code").getAsString(),
                    error.get("message").getAsString(), error.get("retryable").getAsBoolean());
        }
        throw unavailable();
    }

    static boolean verifyRelay(int origin, String time, String received, String content) {
        if (origin <= 0 || time == null || received == null) return false;
        return verify(SecureCredentialStore.read(relayCredentialName()),origin,time,received,content,Instant.now().getEpochSecond());
    }

    static boolean verify(int origin, String time, String received, String content) {
        if (origin <= 0 || time == null || received == null) return false;
        String secret = System.getenv("SMARTSTOCK_STORE_KEYS_PEER_" + origin + "_KEY");
        if (secret == null) {
            try {
                var entry = inboundKeys().get(Integer.toString(origin));
                if (entry != null) secret = entry.getAsString();
            } catch (RuntimeException e) {
                return false;
            }
        }
        return verify(secret, origin, time, received, content, Instant.now().getEpochSecond());
    }

    static boolean verify(String secret, int origin, String time, String received, String content, long now) {
        if (origin <= 0 || !validSecret(secret) || time == null || received == null) return false;
        try {
            long sent = Long.parseLong(time);
            return sent >= now - 120 && sent <= now + 120
                    && LanSecurity.constantTimeEquals(signature(secret, origin, time, content), received);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static String signature(String secret, int origin, String time, String content) {
        return LanSecurity.hmacSha256(secret, PATH + "\n" + origin + "\n" + time + "\n" + content);
    }

    private static boolean validSecret(String secret) {
        return secret != null && secret.length() >= 32 && !secret.isBlank();
    }

    static URI endpoint(String url) {
        URI base;
        try {
            base = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Enter a valid HTTPS origin for the destination store.");
        }
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null || base.getPort() == 0 || base.getPort() > 65535)
            throw new IllegalArgumentException("Enter a valid HTTPS origin for the destination store.");
        return base.resolve(PATH);
    }

    private static String fingerprint(String pin) {
        String normalized = pin.replace(":", "").toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Enter a SHA-256 certificate fingerprint.");
        return normalized;
    }

    private static HttpClient client(String fingerprint) throws Exception {
        var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER);
        if (fingerprint == null || fingerprint.isBlank()) return builder.build();
        String expected = fingerprint(fingerprint);
        var trust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                throw new CertificateException("Client trust is not supported.");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing server certificate.");
                chain[0].checkValidity();
                String actual;
                try {
                    actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()));
                } catch (Exception e) {
                    throw new CertificateException(e);
                }
                if (!LanSecurity.constantTimeEquals(expected, actual)) throw new CertificateException("Store server certificate changed.");
            }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{trust}, null);
        return builder.sslContext(ssl).build();
    }

    private static Failure unavailable() {
        return new Failure(503, "KEY_STORE_UNREACHABLE", "Could not confirm the request with the selected store. Check the connection and retry.", true);
    }

    private static Failure invalidRoute() {
        return new Failure(503, "KEY_STORE_ROUTE_INVALID", "Check the HTTPS route and certificate fingerprint for the selected store.", false);
    }

    static final class Failure extends Exception {
        final int status;
        final String code;
        final boolean retryable;

        Failure(int status, String code, String message, boolean retryable) {
            super(message);
            this.status = status;
            this.code = code;
            this.retryable = retryable;
        }
    }
}
