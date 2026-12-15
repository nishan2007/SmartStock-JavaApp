package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import data.DatabaseConfig;
import data.DatabaseMode;
import data.EnvironmentProfile;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;

/** Only the assigned primary originates this connection. No inbound firewall rule or LAN proxy. */
final class RemoteAdminConnection implements AutoCloseable {
    private static final URI ENDPOINT = URI.create("wss://remote.deckers.gy/primary");
    private static final Gson JSON = new Gson();
    private final LanApiServer api;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> daemon(r,"remote-admin"));
    private final ExecutorService calls = new ThreadPoolExecutor(4,4,0L,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12), r -> daemon(r,"remote-admin-request"));
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private volatile Session current;
    private volatile boolean closed;

    private static Thread daemon(Runnable run,String name) {
        Thread thread = new Thread(run,name);
        thread.setDaemon(true);
        return thread;
    }
    private RemoteAdminConnection(LanApiServer api) { this.api=api; }

    static RemoteAdminConnection start(LanApiServer api) {
        if (EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION || !assigned()) return null;
        RemoteAdminConnection link = new RemoteAdminConnection(api);
        link.timer.scheduleWithFixedDelay(link::tick,1,20,TimeUnit.SECONDS);
        return link;
    }

    private static boolean assigned() {
        DatabaseConfig config = DatabaseConfig.load();
        return config.mode()==DatabaseMode.SERVER && Objects.equals(config.locationId(),1)
                && config.hasPrimaryConnection() && DatabaseConfig.isLoopbackJdbcUrl(config.jdbcUrl())
                && !Boolean.getBoolean("smartstock.remote.disabled");
    }

    private void tick() {
        try {
            if (closed || !assigned() || ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY) {
                disconnect();
                return;
            }
            Session active=current;
            if (active!=null && active.ready && System.nanoTime()-active.seen<TimeUnit.SECONDS.toNanos(50)) {
                active.send(Map.of("ping",true));
                return;
            }
            disconnect();
            Session next=new Session();
            current=next;
            WebSocket socket=client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(ENDPOINT,next).get(12,TimeUnit.SECONDS);
            if (closed || current!=next) socket.abort();
        } catch (Exception e) {
            disconnect();
            if (!closed) System.err.println("Remote Admin connection unavailable. Retrying.");
        }
    }

    private void disconnect() {
        Session old=current;
        current=null;
        if (old!=null && old.socket!=null) old.socket.abort();
    }
    public void close() {
        closed=true;
        timer.shutdownNow();
        disconnect();
        calls.shutdownNow();
    }

    private final class Session implements WebSocket.Listener {
        final StringBuilder fragments=new StringBuilder();
        volatile WebSocket socket;
        volatile boolean ready;
        volatile long seen=System.nanoTime();
        boolean signed;

        public void onOpen(WebSocket ws) {
            socket=ws;
            if (closed || current!=this) ws.abort();
            else ws.request(1);
        }
        public void onError(WebSocket ws,Throwable error) { ready=false; ws.abort(); }
        public CompletionStage<?> onClose(WebSocket ws,int code,String reason) { ready=false; return null; }
        synchronized void send(Object value) {
            if (closed || current!=this) return;
            try { socket.sendText(JSON.toJson(value),true).get(8,TimeUnit.SECONDS); }
            catch (Exception e) { ready=false; socket.abort(); }
        }
        public CompletionStage<?> onText(WebSocket ws,CharSequence text,boolean last) {
            try {
                if (current!=this || closed || fragments.length()+text.length()>512*1024)
                    throw new IllegalStateException();
                fragments.append(text);
                if (last) {
                    JsonObject msg=JsonParser.parseString(fragments.toString()).getAsJsonObject();
                    fragments.setLength(0);
                    seen=System.nanoTime();
                    if (!signed) {
                        signed=true;
                        UUID nonce=UUID.fromString(msg.get("nonce").getAsString());
                        send(Map.of("signature",LanTlsIdentity.signRemoteChallenge(nonce)));
                    } else if (!ready) {
                        if (!msg.get("ready").getAsBoolean()) throw new IllegalStateException();
                        ready=true;
                    } else if (!msg.has("pong")) {
                        calls.execute(()->respond(msg));
                    }
                }
                ws.request(1);
            } catch (Exception e) { ready=false; ws.abort(); }
            return null;
        }
        void respond(JsonObject msg) {
            if (!ready || closed || current!=this) return;
            String id=UUID.fromString(msg.get("id").getAsString()).toString();
            try {
                if (!assigned()) throw new IllegalStateException();
                RemoteAdminExchange request=new RemoteAdminExchange(msg.get("path").getAsString(),
                        msg.get("device").getAsString(),msg.get("auth").getAsString(),msg.get("body").getAsString());
                api.remoteRequest(request);
                send(Map.of("id",id,"status",request.getResponseCode(),"body",request.json()));
            } catch (Exception e) {
                send(Map.of("id",id,"status",503,"body","{\"success\":false,\"error\":{\"code\":\"GATEWAY_UNAVAILABLE\",\"message\":\"Remote request unavailable.\",\"retryable\":true}}"));
            }
        }
    }
}
