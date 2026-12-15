package publishing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.BindException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Opens a private, locally bundled product viewer. No store credentials enter the browser. */
public final class SublimationViewer {
    private static final java.util.concurrent.ScheduledExecutorService EXPIRY =
            Executors.newSingleThreadScheduledExecutor(task -> {
                var thread = new Thread(task, "sublimation-viewer-expiry");
                thread.setDaemon(true);
                return thread;
            });
    private static final Map<String, String> MIME = Map.of(
            "index.html", "text/html; charset=utf-8",
            "viewer.css", "text/css; charset=utf-8",
            "viewer.js", "text/javascript; charset=utf-8",
            "OrbitControls.js", "text/javascript; charset=utf-8",
            "three.module.min.js", "text/javascript; charset=utf-8",
            "three.core.min.js", "text/javascript; charset=utf-8",
            "scene.json", "application/json; charset=utf-8");

    private record Reference(String surfaceId, SublimationSurface.View view, String photo) {}
    private record Scene(String title, Long itemId, Long variantId, SublimationModel model, List<SublimationSurface> surfaces,
                         String artworkSurface, String artwork, List<Reference> references) {}

    private SublimationViewer() {}

    public static void openBlank(String title, SublimationModel model, List<SublimationSurface> surfaces,
                                 Map<String, String> photos) throws IOException {
        openBlank(title, null, null, model, surfaces, photos);
    }

    public static void openBlank(String title, Long itemId, Long variantId, SublimationModel model,
                                 List<SublimationSurface> surfaces, Map<String, String> photos) throws IOException {
        var references = surfaces.stream().flatMap(surface -> surface.views().stream()
                .filter(view -> photos.containsKey(view.asset()))
                .map(view -> new Reference(surface.id(), view, photos.get(view.asset())))).toList();
        open(new Scene(title, itemId, variantId, model, surfaces, null, null, references));
    }

    public static boolean hasModel(Publication publication) {
        return publication.sublimationSurface != null && publication.sublimationSurface.model() != null;
    }

    public static void openDesign(Publication publication, int page, Map<String, String> fields) throws IOException {
        openDesign(publication, page, fields, 0);
    }

    private static void openDesign(Publication publication, int page, Map<String, String> fields, long owner)
            throws IOException {
        if (!hasModel(publication)) throw new IOException("This design has no linked 3D model.");
        publication.validate();
        var binding = publication.sublimationSurface;
        var surface = binding.surface();
        var artwork = artwork(publication, page, fields);
        var references = new java.util.ArrayList<Reference>();
        for (var view : surface.views()) {
            if (publication.assetIds().contains(view.asset()))
                references.add(new Reference(surface.id(), view, Base64.getEncoder().encodeToString(publication.assetBytes(view.asset()))));
        }
        open(new Scene(publication.title, binding.itemId(), binding.variantId(), binding.model(),
                List.of(surface), surface.id(), artwork, references), owner);
    }

    /** Both desktop entry points use the same masked, right-reading artwork. */
    static String artwork(Publication publication, int page, Map<String, String> fields) throws IOException {
        var surface = publication.sublimationSurface.surface();
        double scale = 1600 / Math.max(surface.widthMm(), surface.heightMm());
        int width = (int) Math.ceil(surface.widthMm() * scale);
        int height = (int) Math.ceil(surface.heightMm() * scale);
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var draw = result.createGraphics();
        try {
            draw.scale(width / surface.widthMm(), height / surface.heightMm());
            Area mask = new Area(SublimationSurface.path(surface.outline()));
            for (var exclusion : surface.exclusions()) mask.subtract(new Area(SublimationSurface.path(exclusion)));
            draw.clip(AffineTransform.getScaleInstance(surface.widthMm(), surface.heightMm()).createTransformedShape(mask));
            draw.translate(-publication.sublimationBleed, -publication.sublimationBleed);
            new PublicationRenderer(publication, 2048).artwork(draw, page, fields);
        } finally {
            draw.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(result, "png", bytes)) throw new IOException("PNG rendering is unavailable.");
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    private static void open(Scene scene) throws IOException {
        open(scene, 0);
    }

    private static void open(Scene scene, long owner) throws IOException {
        if (scene.model() == null) throw new IOException("This item has no saved 3D model.");
        byte[] payload = Publication.JSON.toJson(scene).getBytes(StandardCharsets.UTF_8);
        if (com.sun.jna.Platform.isWindows()
                && "smartstudio".equals(System.getProperty("smartstock.client.application"))) {
            try {
                openStudioWindow(payload, owner);
                return;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Opening the 3D preview was interrupted.", ex);
            }
        }
        var listener = bindViewer();
        var server = listener.server();
        String host = "127.0.0.1:" + listener.port();
        String prefix = "/" + UUID.randomUUID() + "/";
        URI uri = URI.create("http://" + host + prefix + "index.html");
        boolean launched = false;
        try {
            server.createContext(prefix, exchange -> serve(exchange, host, prefix, payload));
            // Start from a daemon so abandoned preview tabs cannot keep the application alive.
            EXPIRY.submit(server::start).get();
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
                throw new IOException("A browser could not be opened for the 3D preview.");
            Desktop.getDesktop().browse(uri);
            EXPIRY.schedule(() -> server.stop(0), 2, TimeUnit.MINUTES);
            launched = true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Opening the 3D preview was interrupted.", ex);
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IOException("Could not open the 3D preview.", ex);
        } finally {
            if (!launched) server.stop(0);
        }
    }

    private record Listener(HttpServer server, int port) {}

    private static Listener bindViewer() throws IOException {
        var loopback = InetAddress.getByName("127.0.0.1");
        // A packaged Windows launch can report port zero through HttpServer.getAddress().
        // Bind directly to a known port so the address and Host check agree.
        for (int attempt = 0; attempt < 12; attempt++) {
            int port = ThreadLocalRandom.current().nextInt(49152, 65536);
            try {
                return new Listener(HttpServer.create(new InetSocketAddress(loopback, port), 0), port);
            } catch (BindException busy) {
                // The next attempt binds a different port without releasing a reserved socket.
            }
        }
        throw new IOException("Could not find an available port for the 3D preview.");
    }

    private static void openStudioWindow(byte[] payload, long owner) throws IOException, InterruptedException {
        Path helper;
        try {
            Path library = Path.of(SublimationViewer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            helper = library.resolveSibling("../..").normalize().resolve("product-proof/StudioProductProof.exe");
        } catch (java.net.URISyntaxException ex) {
            throw new IOException("Smart Studio could not locate its 3D preview files.", ex);
        }
        if (!Files.isRegularFile(helper))
            throw new IOException("Smart Studio's 3D preview files are missing. Reinstall the Smart Studio update.");
        Process process = null;
        boolean ready = false;
        try {
            process = new ProcessBuilder(helper.toString(), Long.toString(owner),
                    Long.toString(ProcessHandle.current().pid())).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (var archive = new ZipOutputStream(process.getOutputStream())) {
                for (String file : MIME.keySet()) {
                    archive.putNextEntry(new ZipEntry(file));
                    if (file.equals("scene.json")) archive.write(payload);
                    else try (var stream = SublimationViewer.class.getResourceAsStream("/sublimation-viewer/" + file)) {
                        if (stream == null) throw new IOException("A bundled 3D preview file is missing: " + file);
                        stream.transferTo(archive);
                    }
                    archive.closeEntry();
                }
            }
            Process viewer = process;
            var startup = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try (var output = viewer.inputReader(StandardCharsets.UTF_8)) {
                    return output.readLine();
                } catch (IOException ex) {
                    return null;
                }
            });
            String reply = startup.get(45, TimeUnit.SECONDS);
            ready = "ready".equals(reply);
            if (!ready) throw new IOException(reply != null && reply.startsWith("error: ")
                    ? reply.substring(7) : "Smart Studio's 3D preview closed before it loaded.");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
            throw new IOException("Smart Studio's 3D preview did not finish loading.", ex);
        } finally {
            if (!ready && process != null) process.destroyForcibly();
        }
    }

    private static void serve(HttpExchange exchange, String host, String prefix, byte[] payload) throws IOException {
        try (exchange) {
            String file = exchange.getRequestURI().getPath().substring(prefix.length());
            String type = MIME.get(file);
            if (!host.equals(exchange.getRequestHeaders().getFirst("Host")) || type == null
                    || !"GET".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            byte[] data = payload;
            if (!file.equals("scene.json")) {
                try (var stream = SublimationViewer.class.getResourceAsStream("/sublimation-viewer/" + file)) {
                    if (stream == null) {
                        exchange.sendResponseHeaders(404, -1);
                        return;
                    }
                    data = stream.readAllBytes();
                }
            }
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Type", type);
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src data:; frame-ancestors 'none'");
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    public static void openDesignAsync(Component owner, Publication publication, int page, Map<String, String> fields) {
        var window = owner instanceof java.awt.Window parent ? parent : javax.swing.SwingUtilities.getWindowAncestor(owner);
        long ownerHandle = com.sun.jna.Platform.isWindows() && window != null && window.isDisplayable()
                ? com.sun.jna.Native.getWindowID(window) : 0;
        new javax.swing.SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                openDesign(publication, page, fields, ownerHandle);
                return null;
            }

            @Override protected void done() {
                try { get(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                catch (java.util.concurrent.ExecutionException ex) {
                    javax.swing.JOptionPane.showMessageDialog(owner, ex.getCause().getMessage(),
                            "3D product preview", javax.swing.JOptionPane.WARNING_MESSAGE);
                }
            }
        }.execute();
    }
}
