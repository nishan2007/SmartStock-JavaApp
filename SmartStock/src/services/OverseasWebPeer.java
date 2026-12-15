package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Semaphore;

/** Authenticated, store-to-store forwarding for the employee overseas workspace. */
final class OverseasWebPeer {
    static final String PATH = "/employees/api/v1/overseas-peer";
    static final String STORE = "X-SmartStock-Overseas-Store";
    static final String TIME = "X-SmartStock-Overseas-Time";
    static final String SIGNATURE = "X-SmartStock-Overseas-Signature";
    static final String MANAGED = "X-SmartStock-Managed-Peer";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    // Reserve employee listener capacity to receive requests while local requests are forwarded.
    private static final Semaphore OUTBOUND = new Semaphore(3);

    private OverseasWebPeer() { }

    static JsonObject forward(int origin, int target, String storeName, JsonObject envelope) throws Exception {
        if (origin <= 0 || target <= 0 || origin == target) throw unavailable(storeName);
        String secret = System.getenv("SMARTSTOCK_OVERSEAS_STORE_" + target + "_KEY");
        boolean managed=secret==null&&StoreNetworkProvisioning.managedPeerKey(StoreNetworkProvisioning.StorePeer.OVERSEAS)!=null;
        if (!managed&&(secret==null||secret.length()<32)) throw unavailable(storeName);
        if (!OUTBOUND.tryAcquire()) throw unavailable(storeName);
        try {
            var response=managed?StoreNetworkProvisioning.relay(StoreNetworkProvisioning.StorePeer.OVERSEAS,target,envelope)
                : sendDirect(origin,target,secret,envelope);
            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() == 200 && body.get("ok").getAsBoolean()) return body.getAsJsonObject("data");
            if (response.statusCode() == 400 || response.statusCode() == 409) {
                JsonObject error = body.getAsJsonObject("error");
                throw new EmployeeWebServer.WebError(response.statusCode(), error.get("code").getAsString(), error.get("message").getAsString());
            }
            if (response.statusCode() == 403 && !"PEER_DENIED".equals(body.getAsJsonObject("error").get("code").getAsString())) {
                throw new EmployeeWebServer.WebError(409, "STORE_ACCESS_DENIED", "Your account lacks overseas order access at " + storeName + ".");
            }
            throw unavailable(storeName);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable(storeName);
        } catch (EmployeeWebServer.WebError e) {
            throw e;
        } catch (Exception e) {
            throw unavailable(storeName);
        } finally {
            OUTBOUND.release();
        }
    }

    private static HttpResponse<String> sendDirect(int origin,int target,String secret,JsonObject envelope)throws IOException,InterruptedException{
        String content=envelope.toString(),time=Long.toString(Instant.now().getEpochSecond());
        var request=HttpRequest.newBuilder(URI.create("https://store-"+target+"-web.deckers.gy"+PATH))
            .timeout(Duration.ofSeconds(12)).header("Content-Type","application/json")
            .header(STORE,Integer.toString(origin)).header(TIME,time).header(SIGNATURE,signature(secret,origin,time,content))
            .POST(HttpRequest.BodyPublishers.ofString(content)).build();
        return HTTP.send(request,HttpResponse.BodyHandlers.ofString());
    }

    static boolean verify(int origin, String time, String received, String content) {
        return verify(System.getenv("SMARTSTOCK_OVERSEAS_PEER_" + origin + "_KEY"), origin, time, received,
                content, Instant.now().getEpochSecond());
    }
    static boolean verifyManaged(int origin,String time,String received,String content){
        return verify(StoreNetworkProvisioning.managedPeerKey(StoreNetworkProvisioning.StorePeer.OVERSEAS),
            origin,time,received,content,Instant.now().getEpochSecond());
    }

    static boolean verify(String secret, int origin, String time, String received, String content, long now) {
        if (origin <= 0 || secret == null || secret.length() < 32 || time == null || received == null) return false;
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

    private static EmployeeWebServer.WebError unavailable(String storeName) {
        return new EmployeeWebServer.WebError(503, "OVERSEAS_STORE_UNAVAILABLE",
                "Could not confirm the request with " + storeName + ". Check the store connection and try again.");
    }
}
