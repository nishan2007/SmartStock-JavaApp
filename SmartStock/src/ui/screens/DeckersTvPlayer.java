package ui.screens;

import services.LanApiClient;
import services.LanApiClient.CatalogProduct;
import services.LanApiClient.TvAd;
import services.LanApiClient.TvPlayback;
import services.LanApiClient.TvReport;
import services.LanApiClient.TvState;

import javax.swing.*;
import javax.swing.Timer;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/** The main screen has its own opt-in assignment, separate from every extended output. */
final class DeckersTvPlayer {
    enum Mode { NORMAL, EXTENDED_ONLY, DEDICATED }
    private static Mode mode;
    private static long pausedMainRevision = -1;
    private static final Map<String, DeckersTvPlayer> ACTIVE = new HashMap<>();
    private static Timer monitor;
    private final String output;
    private final boolean dedicated;
    private final Rectangle bounds;
    private final DeckersTvSlide slide = new DeckersTvSlide();
    private final DeckersTvRotation rotation;
    private final Timer identification = new Timer(5000, e -> finishIdentification());
    private Window window;
    private TvPlayback playback = new TvPlayback(10, List.of());
    private boolean loading;
    private long revision;
    private long requestGeneration;
    private Instant nextPoll = Instant.MIN;
    private Instant expires = Instant.MIN;
    private TvReport lastReport;

    private DeckersTvPlayer(String output, boolean dedicated, Rectangle bounds) {
        this.output = output;
        this.dedicated = dedicated;
        this.bounds = bounds;
        identification.setRepeats(false);
        rotation = new DeckersTvRotation(slide, output);
        if (main()) slide.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) pauseMain();
            }
        });
    }

    static boolean eligible(CatalogProduct p) {
        return "INVENTORY".equalsIgnoreCase(p.productType()) && p.quantityOnHand() > 0
                && p.name() != null && !p.name().isBlank() && p.price() != null && p.price().signum() > 0
                && !"SMARTSTOCK-MISC".equalsIgnoreCase(p.sku());
    }

    static List<CatalogProduct> playlist(Collection<Integer> ids, List<CatalogProduct> products) {
        var lookup = products.stream().filter(DeckersTvPlayer::eligible)
                .collect(Collectors.toMap(CatalogProduct::productId, p -> p, (a, b) -> a));
        return ids.stream().distinct().map(lookup::get).filter(Objects::nonNull).toList();
    }

    static void start(Mode launchMode) {
        if (monitor != null) return;
        mode = launchMode;
        monitor = new Timer(500, e -> scan(false));
        monitor.setInitialDelay(0);
        monitor.start();
    }

    static void stop() {
        if (monitor != null) monitor.stop();
        monitor = null;
        ACTIVE.values().forEach(DeckersTvPlayer::close);
        ACTIVE.clear();
        pausedMainRevision = -1;
    }

    static boolean coversMain() {
        var player = ACTIVE.get(LanApiClient.TV_MAIN);
        return player != null && player.window != null && player.window.isShowing();
    }

    static boolean owns(Window window) {
        if (window == null) return false;
        for (var player : ACTIVE.values()) {
            if (player.window == window || player.window instanceof JWindow && player.window.getOwner() == window)
                return true;
        }
        return false;
    }

    static Map<String, Rectangle> extendedOutputs(Map<String, Rectangle> devices, Rectangle primary,
                                                   List<Rectangle> occupied) {
        var result = new LinkedHashMap<String, Rectangle>();
        devices.forEach((id, area) -> {
            if (area.isEmpty() || area.intersects(primary)) return;
            if (occupied.stream().anyMatch(area::intersects)) return;
            // Mirrored outputs cannot show independent ads. Never stack two players.
            if (devices.entrySet().stream().anyMatch(other ->
                    !other.getKey().equals(id) && area.intersects(other.getValue()))) return;
            result.put(id, area);
        });
        return result;
    }

    static String localStatus() {
        long playing = ACTIVE.values().stream().filter(p -> p.slide.displayed() != null).count();
        return "Extended screens connected " + ACTIVE.size() + "    •    Playing " + playing;
    }

    static boolean identify() {
        scan(true);
        return ACTIVE.values().stream().anyMatch(p -> !p.main() && !p.dedicated);
    }

    private boolean main() { return LanApiClient.TV_MAIN.equals(output); }

    static String primaryOutput(Mode mode) {
        return switch (mode) {
            case NORMAL -> LanApiClient.TV_MAIN;
            case DEDICATED -> "Dedicated TV";
            case EXTENDED_ONLY -> null;
        };
    }

    static void refresh(String output) {
        var player = ACTIVE.get(output);
        if (player == null) return;
        player.requestGeneration++;
        player.nextPoll = Instant.MIN;
    }

    private static void scan(boolean identify) {
        var env = GraphicsEnvironment.getLocalGraphicsEnvironment();
        Rectangle primary = env.getDefaultScreenDevice().getDefaultConfiguration().getBounds();
        Map<String, GraphicsConfiguration> outputs = new HashMap<>();
        var devices = env.getScreenDevices();
        var areas = new LinkedHashMap<String, Rectangle>();
        for (var device : devices) areas.put(device.getIDstring(), device.getDefaultConfiguration().getBounds());
        var occupied = Arrays.stream(Frame.getFrames())
                .filter(f -> f.isShowing() && !"DeckersTV".equals(f.getName()))
                .map(f -> f.getGraphicsConfiguration().getBounds()).toList();
        var extended = extendedOutputs(areas, primary, occupied);
        for (var device : devices) {
            if (device.getIDstring().equals(env.getDefaultScreenDevice().getIDstring())) {
                String key = primaryOutput(mode);
                if (key != null) outputs.put(key, device.getDefaultConfiguration());
            } else if (extended.containsKey(device.getIDstring())) {
                outputs.put(device.getIDstring(), device.getDefaultConfiguration());
            }
        }
        ACTIVE.entrySet().removeIf(entry -> {
            var player = entry.getValue();
            var config = outputs.get(entry.getKey());
            if (config != null && config.getBounds().equals(player.bounds)
                    && (player.window == null || (player.window.isShowing()
                    && player.window.getBounds().equals(player.bounds)
                    && player.window.getGraphicsConfiguration().getDevice().getIDstring()
                        .equals(config.getDevice().getIDstring())))) return false;
            player.close();
            return true;
        });
        outputs.forEach((name, config) -> {
            var player = ACTIVE.computeIfAbsent(name, key ->
                    new DeckersTvPlayer(key, mode == Mode.DEDICATED && key.equals("Dedicated TV"), config.getBounds()));
            if (identify && !player.main() && !player.dedicated) player.identification.restart();
            player.tick(config);
        });
    }

    static String format(Rectangle bounds) {
        double aspect = bounds.width / (double) bounds.height;
        if (aspect >= 1.25) return "ad_landscape";
        if (aspect >= .90) return "ad_square";
        return aspect >= .68 ? "ad_portrait" : "ad_story";
    }

    private void tick(GraphicsConfiguration config) {
        Instant now = Instant.now();
        if (now.isAfter(expires) && !playback.ads().isEmpty())
            apply(new TvPlayback(playback.seconds(), List.of(), revision, true, playback.style()));
        if (window == null && (dedicated || playback.enabled() || identification.isRunning())) {
            if (!main() || Arrays.stream(Window.getWindows()).noneMatch(w ->
                    w instanceof Dialog dialog && dialog.isModal() && dialog.isShowing())) open(config);
        }
        if (identification.isRunning() && !((RootPaneContainer)window).getGlassPane().isVisible()) {
            JLabel id = new JLabel(output, SwingConstants.CENTER);
            id.setOpaque(true);
            id.setBackground(ui.design.DeckersPalette.PURPLE);
            id.setForeground(Color.WHITE);
            id.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(24, bounds.width / 15)));
            ((RootPaneContainer)window).setGlassPane(id);
            id.setVisible(true);
        }
        if (loading) return;
        TvReport report = report();
        if (now.isBefore(nextPoll) && report.equals(lastReport)) return;
        loading = true;
        lastReport = report;
        long generation = requestGeneration;
        TvPlayback previous = playback;
        nextPoll = now.plusSeconds(playback.enabled() ? 4 : 7);
        CompletableFuture.supplyAsync(() -> {
            try {
                return LanApiClient.isPaired() ? LanApiClient.tvPlayback(output, report, format(bounds), previous)
                        : new TvPlayback(10, List.of());
            } catch (LanApiClient.LanApiException rejected) {
                return rejected.retryable() ? null : new TvPlayback(10, List.of());
            } catch (Exception unavailable) {
                return null;
            }
        }).whenComplete((response, error) -> SwingUtilities.invokeLater(() -> {
            loading = false;
            if (ACTIVE.get(output) != this || response == null || generation != requestGeneration) return;
            expires = Instant.now().plusSeconds(90);
            apply(response);
        }));
    }

    private TvReport report() {
        TvState state;
        if (identification.isRunning()) state = TvState.IDENTIFYING;
        else if (main() && revision == pausedMainRevision) state = TvState.PAUSED;
        else if (playback.ads().isEmpty()) state = TvState.IDLE;
        else if (window == null || !slide.isShowing() || slide.displayed() == null) state = TvState.WAITING;
        else state = TvState.PLAYING;
        boolean playing = state == TvState.PLAYING;
        return new TvReport(state, revision, playing ? slide.displayed() : null, playing && slide.hasPhoto(),
                playing ? slide.cue() : 0, bounds.width, bounds.height);
    }

    static int updatedIndex(TvAd current, List<TvAd> next) {
        if (current != null) {
            for (int i = 0; i < next.size(); i++) {
                if (next.get(i).productId() == current.productId()) return i;
            }
        }
        return 0;
    }

    private void apply(TvPlayback next) {
        if (main() && next.revision() == pausedMainRevision && next.enabled()) {
            revision = next.revision();
            return;
        }
        revision = next.revision();
        if (next.equals(playback)) return;
        playback = next;
        if (!dedicated && !next.enabled() && !identification.isRunning()) close();
        else if (window != null) rotation.apply(next);
    }

    private void open(GraphicsConfiguration config) {
        if (dedicated || main()) {
            JFrame frame = new JFrame("Deckers TV", config);
            frame.setUndecorated(true);
            frame.setDefaultCloseOperation(dedicated ? JFrame.EXIT_ON_CLOSE : JFrame.DO_NOTHING_ON_CLOSE);
            if (main()) {
                frame.getRootPane().registerKeyboardAction(e -> pauseMain(),
                        KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
                frame.addWindowListener(new java.awt.event.WindowAdapter() {
                    @Override public void windowClosing(java.awt.event.WindowEvent e) { pauseMain(); }
                });
            }
            frame.setContentPane(slide);
            window = frame;
        } else {
            JWindow screen = new JWindow(config);
            screen.setFocusableWindowState(false);
            screen.setAutoRequestFocus(false);
            screen.setContentPane(slide);
            window = screen;
        }
        window.setName("DeckersTV");
        window.setAlwaysOnTop(true);
        window.setCursor(Toolkit.getDefaultToolkit().createCustomCursor(
                new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), new Point(), "Hidden"));
        window.setBounds(bounds);
        window.setVisible(true);
        rotation.apply(playback);
    }

    private void pauseMain() {
        pausedMainRevision = revision;
        playback = new TvPlayback(10, List.of(), revision);
        close();
    }

    private void finishIdentification() {
        if (window == null) return;
        ((RootPaneContainer)window).getGlassPane().setVisible(false);
        if (!dedicated && !playback.enabled()) close();
    }

    private void close() {
        identification.stop();
        rotation.stop();
        if (window != null) window.dispose();
        window = null;
    }
}
