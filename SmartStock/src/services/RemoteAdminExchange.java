package services;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** In-memory adapter for named Remote Admin calls. Never opens a local port or forwards a URL. */
final class RemoteAdminExchange extends HttpExchange {
    private final URI uri;
    private final Headers headers = new Headers();
    private final Headers response = new Headers();
    private final Map<String,Object> attributes = new HashMap<>();
    private final ByteArrayInputStream input;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private int status = -1;

    RemoteAdminExchange(String path, String device, String authorization, String body) {
        if (!path.matches("/v1/[a-z0-9/-]{1,96}") || body.length() > 131072
                || device.length() > 512 || authorization.length() > 1024) {
            throw new IllegalArgumentException("Invalid Remote Admin request");
        }
        uri = URI.create(path);
        if (!device.isBlank()) headers.set("X-SmartStock-Device",device);
        if (!authorization.isBlank()) headers.set("Authorization",authorization);
        input = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }
    String json() { return output.toString(StandardCharsets.UTF_8); }
    public Headers getRequestHeaders() { return headers; }
    public Headers getResponseHeaders() { return response; }
    public URI getRequestURI() { return uri; }
    public String getRequestMethod() { return "/v1/health".equals(uri.getPath()) ? "GET" : "POST"; }
    public HttpContext getHttpContext() { return null; }
    public void close() {}
    public InputStream getRequestBody() { return input; }
    public OutputStream getResponseBody() { return output; }
    public void sendResponseHeaders(int code, long length) throws IOException {
        if (length > 3 * 1024 * 1024) throw new IOException("Remote report is too large");
        status = code;
    }
    public int getResponseCode() { return status; }
    public InetSocketAddress getRemoteAddress() { return null; }
    public InetSocketAddress getLocalAddress() { return null; }
    public String getProtocol() { return "HTTPS"; }
    public Object getAttribute(String key) { return attributes.get(key); }
    public void setAttribute(String key,Object value) { attributes.put(key,value); }
    public void setStreams(InputStream in,OutputStream out) { throw new UnsupportedOperationException(); }
    public HttpPrincipal getPrincipal() { return null; }
}
