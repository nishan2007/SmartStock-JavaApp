package ui.screens;

import services.DeckersTvStyle;
import services.LanApiClient;
import services.LanApiClient.TvAd;
import services.LanApiClient.TvNow;
import services.LanApiClient.TvScreen;
import services.LanApiClient.TvState;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import static ui.screens.DeckersTvUi.*;

/** Read-only polling keeps the live cards separate from the operator's unsaved draft. */
final class DeckersTvMonitor extends JPanel {
    private final JPanel grid = new JPanel(new GridLayout(0, 2, 8, 8));
    private final Map<String, Card> cards = new LinkedHashMap<>();
    private final JLabel message = DeckersSwing.metaLabel("Waiting for player reports…");
    private final Timer poll = new Timer(1250, e -> fetch());
    private final Consumer<TvScreen> select;
    private final Consumer<List<TvScreen>> receivedScreens;
    private final DeckersTvSlide.Loader images;
    private final JScrollPane scroll;
    private final CardLayout modes = new CardLayout();
    private final JPanel feed = row(modes);
    private final Card focus;
    private String selectedId;
    private boolean loading;
    private long received;

    DeckersTvMonitor(Consumer<TvScreen> select, DeckersTvSlide.Loader images, Consumer<List<TvScreen>> receivedScreens) {
        super(new BorderLayout(4, 7));
        this.select = select;
        this.receivedScreens = receivedScreens;
        this.images = images;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(8, 7, 7, 7));
        JPanel content = row(new BorderLayout());
        grid.setOpaque(false);
        content.add(grid, BorderLayout.NORTH);
        scroll = scroll(content);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { sizeCards(); }
        });
        feed.add(scroll, "grid");
        focus = new Card(true);
        feed.add(focus, "focus");
        add(feed);
        add(message, BorderLayout.SOUTH);
    }

    void start() { poll.start(); }

    void stop() {
        poll.stop();
        focus.slide.clear();
        cards.values().forEach(c -> c.slide.clear());
        cards.clear();
        grid.removeAll();
    }

    void selected(TvScreen screen) {
        selectedId = screen == null ? null : screen.id();
        cards.values().forEach(Card::highlight);
    }

    private void sizeCards() {
        if (cards.isEmpty()) return;
        int width = Math.max(250, scroll.getViewport().getWidth());
        int columns = Math.min(cards.size(), width < 455 ? 1 : width < 900 ? 2 : 3);
        int rows = (cards.size()+columns-1) / columns;
        int fit = (scroll.getViewport().getHeight() - 9 * (rows-1)) / rows;
        int desired = Math.min(450, Math.max(175, (width/columns - 24) * 9 / 16 + 68));
        int height = fit >= 165 ? Math.min(fit, desired) : desired;
        grid.setLayout(new GridLayout(0, columns, 9, 9));
        cards.values().forEach(c -> c.setPreferredSize(new Dimension(1, height)));
        grid.revalidate();
    }

    private void fetch() {
        if (loading) {
            if (System.nanoTime() - received > 6_000_000_000L) unavailable();
            return;
        }
        loading = true;
        new SwingWorker<List<TvScreen>, Void>() {
            protected List<TvScreen> doInBackground() throws Exception {
                return LanApiClient.tvScreens();
            }
            protected void done() {
                loading = false;
                if (!poll.isRunning()) return;
                try {
                    display(get());
                } catch (Exception disconnected) {
                    unavailable();
                }
            }
        }.execute();
    }

    private void unavailable() {
        cards.values().forEach(Card::clear);
        focus.clear();
        message.setText("Live preview unavailable. Reconnecting…");
    }

    private void focus(TvScreen screen) {
        if (screen == null) {
            modes.show(feed, "grid");
            focus.clear();
            focus.screen = null;
            sizeCards();
        } else {
            modes.show(feed, "focus");
            focus.updateScreen(screen);
        }
        instructions();
    }

    private void instructions() {
        message.setText(cards.isEmpty() ? "No registered screens." : focus.screen == null
                ? "Select a name to edit or an ad to enlarge." : "Select the ad again to return to all screens.");
    }

    void display(List<TvScreen> screens) {
        received = System.nanoTime();
        if (!List.copyOf(cards.keySet()).equals(screens.stream().map(TvScreen::id).toList())) {
            cards.values().forEach(c -> c.slide.clear());
            cards.clear();
            grid.removeAll();
            for (TvScreen screen : screens) {
                Card card = new Card(false);
                cards.put(screen.id(), card);
                grid.add(card);
            }
            sizeCards();
            grid.repaint();
        }
        for (TvScreen screen : screens) {
            cards.get(screen.id()).updateScreen(screen);
            if (focus.screen != null && screen.id().equals(focus.screen.id())) focus.updateScreen(screen);
        }
        if (focus.screen != null && !cards.containsKey(focus.screen.id())) focus(null);
        receivedScreens.accept(screens);
        instructions();
    }

    static String status(TvScreen screen) {
        TvNow now = screen.now();
        if (!screen.online()) return "Offline";
        if (now == null) return "Awaiting report";
        if (now.revision() != screen.revision() && (screen.enabled() || now.state() == TvState.PLAYING))
            return now.state() == TvState.IDLE ? "Waiting for ads" : "Updating…";
        return switch (now.state()) {
            case PLAYING -> screen.style().shuffle() ? "Live   ·   Shuffle" : "Live   " + now.position() + " / " + now.total();
            case PAUSED -> "Paused";
            case IDENTIFYING -> "Identifying screen";
            case WAITING -> "Waiting for display";
            case IDLE -> screen.enabled() ? "Waiting for ads" : screen.main() ? "Till" : "Stopped";
        };
    }

    private final class Card extends JPanel {
        private final JButton title = button("", DeckersPalette.PURPLE);
        private final JLabel state = hint("");
        private final DeckersTvSlide slide = images == null ? new DeckersTvSlide() : new DeckersTvSlide(images);
        private final JLabel inactive = DeckersSwing.metaLabel("");
        private final CardLayout content = new CardLayout();
        private final JPanel body = row(content);
        private TvScreen screen;
        private TvAd showing;
        private DeckersTvStyle style;
        private int cue;

        Card(boolean large) {
            super(new BorderLayout(2, 4));
            setBackground(DeckersPalette.surface());
            title.setHorizontalAlignment(SwingConstants.LEFT);
            title.setBorder(BorderFactory.createEmptyBorder(4, 5, 4, 5));
            title.putClientProperty("html.disable", Boolean.TRUE);
            title.addActionListener(e -> select.accept(screen));
            var zoom = icon(large ? Control.RESTORE : Control.EXPAND, large ? "All screens" : "Enlarge this screen");
            zoom.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
            zoom.addActionListener(e -> focus(large ? null : screen));
            var top = bar();
            top.add(title);
            top.add(zoom, BorderLayout.EAST);
            inactive.setOpaque(true);
            inactive.setHorizontalAlignment(SwingConstants.CENTER);
            inactive.setBackground(DeckersPalette.background());
            inactive.setForeground(DeckersPalette.muted());
            inactive.setIcon(Control.IDENTIFY);
            inactive.setIconTextGap(7);
            body.add(inactive, "inactive");
            body.add(slide, "ad");
            body.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            body.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) { focus(large ? null : screen); }
            });
            slide.onReady(ok -> {
                if (!ok) {
                    slide.setIdleText("Artwork unavailable");
                    slide.showAd(null, null);
                }
            });
            add(top, BorderLayout.NORTH);
            add(body);
            add(state, BorderLayout.SOUTH);
        }

        void highlight() {
            boolean active = screen != null && screen.id().equals(selectedId);
            setBorder(frame(active ? DeckersPalette.PURPLE : DeckersPalette.border(), 5));
        }

        void updateScreen(TvScreen value) {
            screen = value;
            highlight();
            title.setText(value.label().isBlank() ? value.computer() + " · " + value.output() : value.label());
            title.setToolTipText(value.computer() + " · " + value.output());
            String text = status(value);
            TvNow now = value.now();
            TvAd ad = value.online() && value.enabled() && now != null && now.revision() == value.revision()
                    && now.state() == TvState.PLAYING ? now.ad() : null;
            state.setText(ad == null ? value.computer() + "   ·   " + value.output() : text + "   ·   " + ad.name());
            state.setIcon(SalesTaskVisuals.icon("circle", ad == null ? DeckersPalette.muted() :
                    DeckersPalette.dark() ? DeckersTvArt.MINT : DeckersTvArt.TEAL, 9));
            state.setToolTipText(state.getText());
            if (ad == null) {
                if (showing != null) clear();
                state.setText(value.computer() + "   ·   " + value.output());
                inactive.setText("Till".equals(text) ? "Till   ·   Private" : text);
                content.show(body, "inactive");
                return;
            }
            content.show(body, "ad");
            slide.setAspect(now == null ? 16.0/9 : now.aspect());
            if (!now.photo()) {
                ad = new TvAd(ad.productId(), ad.name(), ad.size(), ad.color(), ad.flavor(), ad.price(), null);
            }
            int nextCue = now.cue();
            if (!Objects.equals(ad, showing) || !value.style().equals(style) || nextCue != cue) {
                showing = ad;
                style = value.style();
                cue = nextCue;
                slide.showAd(ad, null, style, cue, false);
            }
        }

        void clear() {
            showing = null;
            style = null;
            slide.clear();
            inactive.setText("No signal");
            content.show(body, "inactive");
            state.setText("Preview unavailable");
        }
    }
}
