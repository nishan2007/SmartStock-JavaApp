package ui.screens;

import services.DeckersTvStyle;
import services.ImageAssetReference;
import services.LanApiClient.CatalogProduct;
import services.LanApiClient.TvAd;
import ui.design.DeckersPalette;
import ui.screens.DeckersTvPoster.Frame;
import utils.ImageCacheManager;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.image.BufferedImage;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** One presenter for the TV, draft and live wall. Only prepared frames are painted on the till thread. */
final class DeckersTvSlide extends JComponent {
    private static final ExecutorService PLAYERS = workers(2, "deckers-tv-images");
    private static final ExecutorService PREVIEWS = workers(2, "deckers-tv-previews");
    private static final ExecutorService COMPOSER = workers(2, "deckers-tv-posters");
    private static final ExecutorService EFFECTS = workers(2, "deckers-tv-transitions");
    private static final class Standby {
        static final CompletableFuture<BufferedImage> WELCOME = CompletableFuture.supplyAsync(() ->
                DeckersTvPoster.render(640, 360, null, null, DeckersTvStyle.DEFAULT, 0, "Welcome"), COMPOSER);
    }
    private static ExecutorService workers(int count, String name) {
        return Executors.newFixedThreadPool(count, r -> {
            Thread thread = new Thread(r, name);
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 2);
            return thread;
        });
    }

    @FunctionalInterface interface Loader { BufferedImage load(TvAd ad, String output); }
    private record Request(TvAd ad, String output, DeckersTvStyle style, int cue, String idle) {}
    private record Photo(TvAd ad, String output, CompletableFuture<BufferedImage> image) {
        boolean matches(TvAd next, String key) {
            return Objects.equals(output, key) && Objects.equals(ad, next);
        }
    }
    private record Prepared(Request request, Frame frame, boolean photo, Dimension pixels) {}

    private final Timer animation = new Timer(33, e -> tick());
    private final Timer resize = new Timer(110, e -> compose());
    private final Loader loader;
    private Consumer<Boolean> ready = ok -> {};
    private String idle = "Select a product to preview";
    private Request requested;
    private Photo source, preload;
    private Prepared visible;
    private Frame outgoing;
    private CompletableFuture<Prepared> job;
    private CompletableFuture<BufferedImage> step;
    private BufferedImage motion, spare;
    private long started;
    private boolean announce, animate;
    private double aspect;

    DeckersTvSlide() { this(DeckersTvSlide::loadPhoto); }

    DeckersTvSlide(Loader loader) {
        this.loader = loader;
        setOpaque(true);
        setFocusable(false);
        setMinimumSize(new Dimension(1, 1));
        resize.setRepeats(false);
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) {
                if (requested == null) return;
                if (visible == null && job == null) compose();
                else resize.restart();
            }
        });
    }

    void onReady(Consumer<Boolean> listener) { ready = listener; }

    void setIdleText(String text) {
        if (Objects.equals(idle, text)) return;
        idle = text;
        if (requested != null && requested.ad() == null) showAd(null, requested.output());
    }

    void setAspect(double ratio) {
        double value = Double.isFinite(ratio) && ratio > 0 ? ratio : 0;
        if (value == aspect) return;
        aspect = value;
        if (requested != null) resize.restart();
        repaint();
    }

    boolean hasPhoto() { return visible != null && visible.photo(); }
    TvAd displayed() { return visible == null ? null : visible.request().ad(); }
    int cue() { return visible == null ? 0 : visible.request().cue(); }
    int motionMillis() {
        return animation.isRunning() ? DeckersTvMotion.duration(visible.request().style(), visible.frame()) : 0;
    }

    void showProduct(CatalogProduct item) { showAd(item == null ? null : ad(item), null); }

    static TvAd ad(CatalogProduct p) {
        return new TvAd(p.productId(), p.name(), p.size(), p.color(), p.flavor(), p.price(), p.imageUrl());
    }

    void showAd(TvAd item, String output) { showAd(item, output, DeckersTvStyle.DEFAULT, 0, false); }

    void showAd(TvAd item, String output, DeckersTvStyle style, int cue, boolean transition) {
        cancelJob();
        finishMotion();
        animate = transition && item != null;
        announce = item != null;
        requested = new Request(item, output, style, cue, idle);
        if (!animate) {
            visible = null;
            if (output != null && !Standby.WELCOME.isDone())
                Standby.WELCOME.thenRun(this::repaint);
        }
        if (source == null || !source.matches(item, output)
                || source.image().isDone() && source.image().getNow(null) == null) {
            if (source != null) source.image().cancel(false);
            if (preload != null && preload.matches(item, output)) {
                source = preload;
                preload = null;
            } else source = photo(item, output);
        }
        preload(null, output);
        compose();
        repaint();
    }

    /** At most one future slide is held. The current one stays visible until its replacement is ready. */
    void preload(TvAd item, String output) {
        if (preload != null && preload.matches(item, output)) return;
        if (preload != null) preload.image().cancel(false);
        preload = item == null || source != null && source.matches(item, output) ? null : photo(item, output);
    }

    private Photo photo(TvAd item, String output) {
        if (item == null || item.imageUrl() == null || item.imageUrl().isBlank())
            return new Photo(item, output, CompletableFuture.completedFuture(null));
        return new Photo(item, output, CompletableFuture.supplyAsync(() -> loader.load(item, output),
                output == null ? PREVIEWS : PLAYERS).exceptionally(error -> null));
    }

    private void compose() {
        if (requested == null || getWidth() <= 0 || getHeight() <= 0) return;
        Dimension pixels = pixels();
        if (!announce && visible != null && requested.equals(visible.request()) && visible.pixels().equals(pixels)) return;
        cancelJob();
        Request r = requested;
        boolean motion = animate;
        var task = source.image().thenApplyAsync(image -> {
            if (r.ad() != null && r.ad().artwork() != null && image == null) return null;
            Frame frame = DeckersTvPoster.prepare(pixels.width, pixels.height, r.ad(), image, r.style(),
                    r.cue(), r.idle(), motion);
            return new Prepared(r, frame, image != null, pixels);
        }, COMPOSER);
        job = task;
        task.whenComplete((prepared, error) -> SwingUtilities.invokeLater(() -> {
            if (task != job || requested != r) return;
            job = null;
            boolean notify = announce;
            announce = false;
            if (prepared != null) {
                finishMotion();
                if (animate && visible != null && isShowing() && DeckersTvMotion.duration(r.style(), prepared.frame()) > 0) {
                    outgoing = visible.frame();
                    started = System.nanoTime();
                    animation.start();
                }
                visible = prepared;
            }
            animate = false;
            repaint();
            if (notify) ready.accept(prepared != null);
        }));
    }

    private void cancelJob() {
        resize.stop();
        if (job != null) job.cancel(false);
        job = null;
    }

    private void finishMotion() {
        animation.stop();
        if (step != null) step.cancel(false);
        step = null;
        motion = spare = null;
        outgoing = null;
    }

    private void tick() {
        long time = elapsed();
        if (!isShowing() || time >= motionMillis()) {
            finishMotion();
            repaint();
            return;
        }
        // Only one frame can be in flight per screen. If rendering is slow, advance by the
        // clock on the next tick instead of queueing frames or blocking cashier input.
        if (step != null) return;
        Prepared next = visible;
        Frame old = outgoing;
        BufferedImage buffer = spare;
        spare = null;
        var task = CompletableFuture.supplyAsync(() -> {
            Dimension size = next.pixels();
            BufferedImage frame = buffer != null ? buffer :
                    new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = frame.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                DeckersTvMotion.paint(g, size.width, size.height, old, next.frame(),
                        next.request().style(), next.request().cue(), time);
            } finally { g.dispose(); }
            return frame;
        }, EFFECTS);
        step = task;
        task.whenComplete((frame, failure) -> SwingUtilities.invokeLater(() -> {
            if (task != step) return;
            step = null;
            if (failure != null || elapsed() >= motionMillis()) finishMotion();
            else {
                spare = motion;
                motion = frame;
            }
            repaint();
        }));
    }

    private long elapsed() { return (System.nanoTime() - started) / 1_000_000L; }

    void clear() {
        cancelJob();
        finishMotion();
        preload(null, null);
        if (source != null) source.image().cancel(false);
        requested = null;
        source = null;
        visible = null;
        repaint();
    }

    @Override public void removeNotify() {
        clear();
        super.removeNotify();
    }

    private static BufferedImage loadPhoto(TvAd item, String output) {
        String url = item.imageUrl();
        if (!ImageCacheManager.isRemoteImageUrl(url)) return null;
        BufferedImage source;
        try {
            source = output != null && ImageAssetReference.isAssetReference(url)
                    ? ImageCacheManager.loadTvImage(output, url, item.artwork()) : ImageCacheManager.loadImage(url);
        } catch (Exception unavailable) {
            return null;
        }
        if (source == null) return null;
        double scale = (item.artwork() == null ? 1100.0 : 1920.0) / Math.max(source.getWidth(), source.getHeight());
        if (scale >= 1) return source;
        BufferedImage small = new BufferedImage(Math.max(1, (int)(source.getWidth() * scale)),
                Math.max(1, (int)(source.getHeight() * scale)), BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = small.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(source, 0, 0, small.getWidth(), small.getHeight(), null);
        } finally { g.dispose(); }
        return small;
    }

    static String title(CatalogProduct p) {
        return Stream.of(p.name(), p.size(), p.color(), p.flavor())
                .filter(s -> s != null && !s.isBlank()).map(String::strip).distinct()
                .collect(Collectors.joining(" · "));
    }

    static void paintArtwork(Graphics2D g, BufferedImage art, int width, int height) {
        double fit = Math.min(width / (double) art.getWidth(), height / (double) art.getHeight());
        int w = (int) Math.round(art.getWidth() * fit), h = (int) Math.round(art.getHeight() * fit);
        g.drawImage(art, (width - w) / 2, (height - h) / 2, w, h, null);
    }

    private Rectangle area() {
        int width = getWidth(), height = getHeight();
        if (aspect > 0) {
            width = Math.min(width, (int)Math.round(height * aspect));
            height = Math.min(height, (int)Math.round(width / aspect));
        }
        return new Rectangle((getWidth()-width)/2, (getHeight()-height)/2, width, height);
    }

    private Dimension pixels() {
        var area = area();
        var config = getGraphicsConfiguration();
        int w = Math.max(1, area.width), h = Math.max(1, area.height);
        double scale = config == null ? 1.0 : config.getDefaultTransform().getScaleX();
        scale = Math.min(scale, Math.min(1920.0 / Math.max(w, h), Math.sqrt(2073600.0 / w / h)));
        return new Dimension(Math.max(1, (int)Math.round(w * scale)), Math.max(1, (int)Math.round(h * scale)));
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D)graphics.create();
        try {
            Rectangle area = area();
            g.setColor(aspect > 0 ? Color.BLACK : DeckersPalette.PURPLE);
            g.fillRect(0, 0, getWidth(), getHeight());
            if (area.isEmpty()) return;
            g.translate(area.x, area.y);
            g.clipRect(0, 0, area.width, area.height);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (visible != null) {
                if (motion != null) g.drawImage(motion, 0, 0, area.width, area.height, null);
                else if (outgoing != null) outgoing.draw(g, 0, 0, area.width, area.height, 1);
                else visible.frame().draw(g, 0, 0, area.width, area.height, 1);
            } else if (!isDisplayable() && requested != null && source.image().isDone()) {
                // A one-shot offscreen print has no display peer or resize event.
                var frame = DeckersTvPoster.render(area.width, area.height, requested.ad(), source.image().getNow(null),
                        requested.style(), requested.cue(), requested.idle());
                g.drawImage(frame, 0, 0, null);
            } else if (requested != null && requested.output() != null) {
                BufferedImage standby = Standby.WELCOME.getNow(null);
                if (standby != null) {
                    g.setColor(DeckersTvArt.INK);
                    g.fillRect(0, 0, area.width, area.height);
                    paintArtwork(g, standby, area.width, area.height);
                }
            }
        } finally { g.dispose(); }
    }
}
