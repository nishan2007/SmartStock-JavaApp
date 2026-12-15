package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.concurrent.Semaphore;

/** The managed relay authenticates both store servers. Browser sessions never carry peer credentials. */
final class CrossStoreOrderPeer {
    static final String PATH = "/employees/api/v1/custom-orders-peer";
    static final String ORIGIN = "X-SmartStock-Order-Store";
    static final String TIME = "X-SmartStock-Order-Time";
    static final String SIGNATURE = "X-SmartStock-Order-Signature";
    private static final StoreNetworkProvisioning.StorePeer PEER =
            StoreNetworkProvisioning.StorePeer.CUSTOM_ORDERS;
    private static final Semaphore outbound = new Semaphore(3);

    private CrossStoreOrderPeer() {}

    static boolean configured() {
        return StoreNetworkProvisioning.managedPeerKey(PEER) != null;
    }

    static JsonObject request(int target, String action, JsonObject payload) throws Exception {
        if (!configured() || !outbound.tryAcquire()) throw unavailable();
        try {
            JsonObject envelope = new JsonObject();
            envelope.addProperty("target", target);
            envelope.addProperty("action", action);
            envelope.add("payload", payload);
            var response = StoreNetworkProvisioning.relay(PEER, target, envelope);
            var body = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() == 200 && body.has("data")) return body.getAsJsonObject("data");
            if (response.statusCode() == 403) {
                throw new EmployeeWebServer.WebError(409, "ORDER_STORE_DENIED",
                        "The other store denied access to this order.");
            }
            if (response.statusCode() == 409 && body.has("error")) {
                throw new EmployeeWebServer.WebError(409, "ORDER_REJECTED",
                        body.getAsJsonObject("error").get("message").getAsString());
            }
            throw unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (EmployeeWebServer.WebError rejected) {
            throw rejected;
        } catch (Exception failed) {
            throw unavailable();
        } finally {
            outbound.release();
        }
    }

    static boolean verify(int origin, String time, String signature, String body) {
        return verify(StoreNetworkProvisioning.managedPeerKey(PEER), origin, time, signature,
                body, Instant.now().getEpochSecond());
    }

    static boolean verify(String secret, int origin, String time, String signature, String body, long now) {
        if (secret == null || secret.length() < 32 || origin <= 0 || time == null || signature == null) return false;
        try {
            long timestamp = Long.parseLong(time);
            return timestamp >= now - 120 && timestamp <= now + 120 && LanSecurity.constantTimeEquals(
                    LanSecurity.hmacSha256(secret, PATH + "\n" + origin + "\n" + time + "\n" + body), signature);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    static EmployeeWebServer.WebError unavailable() {
        return new EmployeeWebServer.WebError(503, "ORDER_STORE_UNAVAILABLE",
                "The other store could not confirm this request. Check the connection and try again.");
    }
}
