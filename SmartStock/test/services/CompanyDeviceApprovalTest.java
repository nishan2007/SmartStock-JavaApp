package services;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompanyDeviceApprovalTest {
    @Test void retriesOnlyTransientResponsesOnce() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                int status = Integer.parseInt(exchange.getRequestURI().getPath().substring(1));
                exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? status : 200, -1);
            }
        });
        server.start();
        try {
            var client = HttpClient.newHttpClient();
            for (int first : new int[]{200, 401, 403, 404, 429, 502, 503, 504, 524}) {
                calls.set(0);
                var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/" + first);
                var request = HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.noBody()).build();
                var response = CompanyDeviceApproval.lookup(() ->
                        client.send(request, HttpResponse.BodyHandlers.ofByteArray()));
                assertEquals(first >= 502 ? 200 : first, response.statusCode());
                assertEquals(first >= 502 ? 2 : 1, calls.get());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void persistentTimeoutStopsAfterTwoAttemptsAndTlsFailureStopsImmediately() {
        var calls = new AtomicInteger();
        assertThrows(HttpTimeoutException.class, () -> CompanyDeviceApproval.lookup(() -> {
            calls.incrementAndGet();
            throw new HttpTimeoutException("timeout");
        }));
        assertEquals(2, calls.get());
        calls.set(0);
        assertThrows(SSLHandshakeException.class, () -> CompanyDeviceApproval.lookup(() -> {
            calls.incrementAndGet();
            throw new SSLHandshakeException("untrusted");
        }));
        assertEquals(1, calls.get());
    }
}
