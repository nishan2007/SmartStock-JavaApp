package services;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Looks up company browser approval and the current session at the shared authority. */
record CompanyDeviceApproval(UUID deviceId, String name, boolean rememberLogin, Set<String> apps, String employeeKey,
                             UUID authUserId, String assurance, String projectRef) {
    static final String PATH = "/employees/mobile-management/company-device";
    static final String SESSION_HEADER = "X-Deckers-Company-Session";
    private static final String HEADER = "X-Deckers-Company-Device";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final Semaphore OUTBOUND = new Semaphore(4);

    CompanyDeviceApproval {
        apps = Set.copyOf(apps);
    }

    CompanyDeviceApproval(UUID deviceId,String name,boolean rememberLogin,Set<String> apps,String employeeKey) {
        this(deviceId,name,rememberLogin,apps,employeeKey,null,null,null);
    }

    static boolean authorityEnabled() {
        return "true".equalsIgnoreCase(System.getenv("SMARTSTOCK_COMPANY_DEVICE_AUTHORITY"));
    }

    static CompanyDeviceApproval forStore(HttpExchange exchange, boolean selectedStore) throws Exception {
        String company = exchange.getRequestHeaders().getFirst(HEADER);
        if (company == null) return null;
        if (!selectedStore || !DeckersWorkspace.ORIGIN.equals(exchange.getRequestHeaders().getFirst("Origin"))
                || !"1".equals(company)) {
            throw new MobileDeviceService.Denied(403, "ORIGIN_DENIED", "Use the selected store in Deckers Apps.");
        }
        String credential = MobileDeviceService.credential(exchange);
        if (credential == null || !credential.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new MobileDeviceService.Denied(401, "DEVICE_REQUIRED", "Approve this browser in Deckers Apps.");
        }
        String session = exchange.getRequestHeaders().getFirst(SESSION_HEADER);
        if (session == null || !session.matches("[a-f0-9]{64}")) throw sessionRequired();
        try {
            if (!OUTBOUND.tryAcquire(750, TimeUnit.MILLISECONDS)) throw unavailable("busy");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable("interrupted");
        }
        try {
            var request = HttpRequest.newBuilder(URI.create(DeckersWorkspace.ORIGIN + PATH))
                    .timeout(Duration.ofSeconds(5)).header("Origin", DeckersWorkspace.ORIGIN)
                    .header("Cookie", MobileDeviceService.COOKIE + "=" + credential)
                    .header(SESSION_HEADER, session)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            var response = lookup(() -> HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray()));
            if (response.body().length > 4096) throw unavailable("oversized response");
            if (response.statusCode() == 401) {
                var error = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonObject();
                if ("COMPANY_SESSION_REQUIRED".equals(error.getAsJsonObject("error").get("code").getAsString()))
                    throw sessionRequired();
                throw new MobileDeviceService.Denied(401, "DEVICE_REVOKED", "This browser no longer has company approval.");
            }
            if (response.statusCode() != 200) throw unavailable("HTTP " + response.statusCode());
            var data = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonObject();
            Set<String> apps = new LinkedHashSet<>();
            for (var key : data.getAsJsonArray("apps")) apps.add(MobileDeviceService.app(key.getAsString()).key());
            String employeeKey = data.get("employeeKey").getAsString();
            if (!employeeKey.matches("[a-f0-9]{64}")) throw unavailable();
            UUID authUserId=null;
            String assurance=null,projectRef=null;
            if(data.has("session")) {
                var proof=data.getAsJsonObject("session");
                authUserId=UUID.fromString(proof.get("authUserId").getAsString());
                assurance=proof.get("assurance").getAsString();
                projectRef=proof.get("projectRef").getAsString();
                if(!LanSecurity.constantTimeEquals(employeeKey,LanSecurity.sha256(authUserId.toString())))throw unavailable();
            }
            return new CompanyDeviceApproval(UUID.fromString(data.get("deviceId").getAsString()),
                    data.get("name").getAsString(), data.get("rememberLogin").getAsBoolean(), apps, employeeKey,
                    authUserId,assurance,projectRef);
        } catch (IOException | RuntimeException e) {
            throw unavailable(e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } finally {
            OUTBOUND.release();
        }
    }

    @FunctionalInterface
    interface Lookup {
        HttpResponse<byte[]> send() throws IOException, InterruptedException;
    }

    // Only repeat the authority lookup, never the employee's store operation.
    static HttpResponse<byte[]> lookup(Lookup lookup) throws IOException, InterruptedException {
        try {
            var response = lookup.send();
            int status = response.statusCode();
            if (status != 502 && status != 503 && status != 504 && (status < 520 || status > 524))
                return response;
        } catch (javax.net.ssl.SSLException e) {
            throw e;
        } catch (IOException transientFailure) {
            // A stale connection or timeout can clear on the second attempt.
        }
        Thread.sleep(200);
        return lookup.send();
    }

    void requireAny(java.util.Collection<String> requested) throws MobileDeviceService.Denied {
        if (requested.stream().noneMatch(apps::contains)) {
            throw new MobileDeviceService.Denied(403, "DEVICE_APP_DISABLED", "This web app is disabled for this device.");
        }
    }

    void requireEmployee(UUID authUserId) throws MobileDeviceService.Denied {
        if (!LanSecurity.constantTimeEquals(employeeKey, LanSecurity.sha256(authUserId.toString())))
            throw new MobileDeviceService.Denied(401, "STORE_EMPLOYEE_MISMATCH", "Use your signed-in Deckers employee account at this store.");
    }

    static MobileDeviceService.Denied sessionRequired() {
        return new MobileDeviceService.Denied(401, "COMPANY_SESSION_REQUIRED", "Sign in to Deckers Apps again.");
    }

    private static MobileDeviceService.Denied unavailable() {
        return unavailable("invalid approval proof");
    }

    private static MobileDeviceService.Denied unavailable(String reason) {
        System.getLogger(CompanyDeviceApproval.class.getName()).log(System.Logger.Level.WARNING,
                "Company device approval unavailable: {0}", reason);
        return new MobileDeviceService.Denied(503, "DEVICE_APPROVAL_UNAVAILABLE", "Company device approval could not be verified. Try again.");
    }
}
