package ui.screens;

import services.DeckersTvStyle;
import services.LanApiClient.TvAd;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import static ui.screens.DeckersTvUi.*;
import static ui.screens.DeckersTvUi.Control.*;

/** Runs a private draft. Format selection only affects this preview, never the live TV. */
final class DeckersTvPreview extends JPanel {
    private final DeckersTvSlide slide;
    private final DeckersTvSequence sequence = new DeckersTvSequence();
    private final Timer rotation = new Timer(10000, e -> step(true));
    private final JButton previous = icon(BACK, "Previous ad");
    private final JButton toggle = icon(PLAY, "Play draft");
    private final JButton next = icon(NEXT, "Next ad");
    private final JLabel title = DeckersSwing.metaLabel("Draft");
    private final JLabel position = hint("");
    private final JComboBox<String> sizes = new JComboBox<>(new String[]{
            "Screen", "16:9   Wide", "1:1   Square", "4:5   Portrait", "9:16   Story"});
    private final Consumer<String> formatChanged;
    private DeckersTvStyle style = DeckersTvStyle.DEFAULT;
    private List<TvAd> items = List.of();
    private TvAd picked;
    private String emptyText = "Select a product to preview";
    private int seconds = 10, cue, failed;
    private boolean playing, loading;
    private double aspect = 16.0 / 9;

    DeckersTvPreview(Consumer<String> formatChanged, DeckersTvSlide.Loader images) {
        super(new BorderLayout(6, 8));
        this.formatChanged = formatChanged;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(9, 8, 8, 8));
        slide = images == null ? new DeckersTvSlide() : new DeckersTvSlide(images);
        slide.onReady(this::loaded);
        slide.setAspect(aspect);
        slide.setPreferredSize(new Dimension(1, 1));
        add(slide);
        rotation.setRepeats(false);
        var footer = row(new BorderLayout(6, 7));
        var info = bar();
        title.putClientProperty("html.disable", true);
        info.add(title);
        info.add(position, BorderLayout.EAST);
        footer.add(info, BorderLayout.NORTH);
        var transport = bar();
        previous.addActionListener(e -> step(false));
        next.addActionListener(e -> step(true));
        toggle.addActionListener(e -> {
            if (playing) pause();
            else {
                playing = true;
                if (picked != null && !items.isEmpty()) {
                    picked = null;
                    present(true);
                } else if (!loading) startTimer();
                updateButtons();
            }
        });
        sizes.setFont(hint("").getFont());
        combo(sizes);
        sizes.getAccessibleContext().setAccessibleName("Simulate screen size");
        sizes.setToolTipText("Preview another format. Playback always uses the actual screen shape.");
        sizes.setPreferredSize(new Dimension(132, 34));
        sizes.addActionListener(e -> {
            pause();
            slide.setAspect(ratio());
            formatChanged.accept(format());
        });
        transport.add(sizes, BorderLayout.WEST);
        transport.add(group(previous, toggle, next), BorderLayout.EAST);
        footer.add(transport);
        add(footer, BorderLayout.SOUTH);
        updateButtons();
    }

    private double ratio() {
        return switch (sizes.getSelectedIndex()) {
            case 1 -> 16.0 / 9;
            case 2 -> 1;
            case 3 -> .8;
            case 4 -> 9.0 / 16;
            default -> aspect;
        };
    }

    String format() { return DeckersTvPlayer.format(new Rectangle((int)Math.round(ratio() * 10000), 10000)); }

    void screen(double aspect) {
        pause();
        this.aspect = aspect;
        cue = 0;
        picked = null;
        slide.clear();
        sizes.setSelectedIndex(0);
        slide.setAspect(aspect);
    }

    void contents(List<TvAd> ads, DeckersTvStyle style, int seconds, String emptyText) {
        pause();
        TvAd anchor = current();
        this.style = style;
        this.seconds = seconds;
        this.emptyText = emptyText;
        items = List.copyOf(ads);
        picked = null;
        failed = 0;
        sequence.reset(items, style.shuffle(), anchor);
        cue = sequence.size() == 0 ? 0 : sequence.position() - 1;
        present(false);
    }

    void appearance(DeckersTvStyle value, int seconds) {
        boolean shuffled = value.shuffle() != style.shuffle();
        if (shuffled) sequence.reset(items, value.shuffle(), sequence.current());
        boolean changed = !style.equals(value);
        style = value;
        this.seconds = seconds;
        if (changed && current() != null) present(true);
        else if (playing && !loading) startTimer();
        updateButtons();
    }

    void select(TvAd ad) {
        if (ad == null || Objects.equals(ad, current())) return;
        pause();
        failed = 0;
        if (items.contains(ad)) {
            picked = null;
            sequence.reset(items, style.shuffle(), ad);
            cue = sequence.position()-1;
        } else {
            picked = ad;
            cue++;
        }
        present(true);
    }

    private TvAd current() { return picked != null ? picked : sequence.current(); }

    private void step(boolean forward) {
        if (current() == null) return;
        if (picked != null && !items.isEmpty()) picked = null;
        else if (forward) sequence.next();
        else sequence.previous();
        cue = Math.floorMod(cue + (forward ? 1 : -1), 1008000);
        present(true);
    }

    private void present(boolean animate) {
        rotation.stop();
        var ad = current();
        loading = ad != null;
        slide.setIdleText(emptyText);
        slide.showAd(ad, null, style, cue, animate);
        title.setText(ad == null ? emptyText : ad.name());
        title.setToolTipText(title.getText());
        position.setText(picked != null ? "Sample" : ad == null ? "" : sequence.position() + " / " + sequence.size());
        updateButtons();
    }

    private void loaded(boolean ok) {
        loading = false;
        if (!ok) {
            if (playing && ++failed < sequence.size()) {
                step(true);
                return;
            }
            pause();
            failed = 0;
            slide.setIdleText("Artwork unavailable");
            slide.showAd(null, null);
            title.setText("Could not load this ad. Try the next one.");
        } else {
            failed = 0;
            if (playing) startTimer();
        }
    }

    private void startTimer() {
        slide.preload(sequence.peek(), null);
        rotation.setInitialDelay(seconds * 1000 + slide.motionMillis());
        rotation.restart();
    }

    private void updateButtons() {
        boolean many = items.size() > 1 || (picked != null && !items.isEmpty());
        boolean mix = current() != null && current().artwork() == null && style.design() == DeckersTvStyle.Design.MIX;
        previous.setEnabled(many || mix);
        next.setEnabled(many || mix);
        boolean canPlay = many || mix && style.transition() != DeckersTvStyle.Transition.OFF;
        if (!canPlay && playing) {
            playing = false;
            rotation.stop();
        }
        toggle.setEnabled(canPlay);
        toggle.setIcon(playing ? PAUSE : PLAY);
        String text = playing ? "Pause draft" : "Play draft";
        toggle.setToolTipText(text);
        toggle.getAccessibleContext().setAccessibleName(text);
    }

    void pause() {
        playing = false;
        rotation.stop();
        slide.preload(null, null);
        updateButtons();
    }

    void stop() {
        pause();
        slide.clear();
    }
}
