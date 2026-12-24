package ui.screens;

import services.DeckersTvStyle;
import services.LanApiClient.TvAd;
import services.LanApiClient.TvPlayback;

import javax.swing.Timer;

/** The independent rotation of one screen. All state changes happen on the Swing event thread. */
final class DeckersTvRotation {
    private final DeckersTvSequence sequence = new DeckersTvSequence();
    private final Timer rotate = new Timer(10000, e -> advance());
    private final DeckersTvSlide slide;
    private final String output;
    private TvPlayback playback;
    private int cue, failedArtwork;
    private boolean preparing;

    DeckersTvRotation(DeckersTvSlide slide, String output) {
        this.slide = slide;
        this.output = output;
        rotate.setRepeats(false);
        slide.setIdleText("Welcome");
        slide.onReady(this::prepared);
    }

    void stop() {
        rotate.stop();
        preparing = false;
        failedArtwork = cue = 0;
        playback = null;
        sequence.reset(java.util.List.of(), false, null);
        slide.clear();
    }

    int scheduledMillis() { return rotate.isRunning() ? rotate.getInitialDelay() : 0; }

    void apply(TvPlayback next) {
        TvPlayback previous = playback;
        if (next.equals(previous)) return;
        playback = next;
        TvAd current = sequence.current();
        if (previous == null || !next.ads().equals(previous.ads()) || next.style().shuffle() != previous.style().shuffle())
            sequence.reset(next.ads(), next.style().shuffle(), current);
        failedArtwork = 0;
        if (next.ads().isEmpty()) {
            rotate.stop();
            preparing = false;
            slide.showAd(null, output);
            return;
        }
        TvAd visible = slide.displayed();
        boolean currentEligible = visible != null && next.ads().contains(visible);
        boolean same = previous != null && sequence.current().equals(current) && previous.style().equals(next.style());
        if (same && (currentEligible || visible == null && preparing)) {
            if (preparing) return;
            if (rotate.isRunning() && next.seconds() == previous.seconds() && rotates()) {
                slide.preload(sequence.peek(), output);
                return;
            }
            prepared(true);
            return;
        }
        // A removed item or an outdated price must disappear even if the incoming photo is slow.
        present(currentEligible);
    }

    private boolean rotates() {
        return sequence.size() > 1 || sequence.size() == 1 && sequence.current().artwork() == null
                && playback.style().design() == DeckersTvStyle.Design.MIX
                && playback.style().transition() != DeckersTvStyle.Transition.OFF;
    }

    private void present(boolean transition) {
        rotate.stop();
        preparing = sequence.current() != null;
        slide.showAd(sequence.current(), output, playback.style(), cue, transition);
    }

    private void prepared(boolean ok) {
        preparing = false;
        rotate.stop();
        if (sequence.current() == null) return;
        if (!ok) {
            if (++failedArtwork < sequence.size()) {
                advance();
                return;
            }
            failedArtwork = 0;
            slide.showAd(null, output);
            schedule(Math.max(10000, playback.seconds() * 1000));
            return;
        }
        failedArtwork = 0;
        if (rotates()) {
            slide.preload(sequence.peek(), output);
            schedule(playback.seconds() * 1000 + slide.motionMillis());
        } else {
            slide.preload(null, output);
            if (!slide.hasPhoto() && sequence.current().imageUrl() != null && !sequence.current().imageUrl().isBlank())
                schedule(60000);
        }
    }

    private void schedule(int millis) {
        rotate.setInitialDelay(millis);
        rotate.restart();
    }

    void advance() {
        if (sequence.next() == null) return;
        cue = cue == Integer.MAX_VALUE ? 0 : cue + 1;
        present(true);
    }
}
