package services;

import services.LanApiClient.TvNow;
import services.LanApiClient.TvPlayback;
import services.LanApiClient.TvReport;
import services.LanApiClient.TvState;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Short-lived player reports. Only server-issued catalog content can reach a viewer. */
final class DeckersTvLive {
    private record Key(int store, UUID device, String output) {}
    private record Entry(TvNow now, Instant expires) {}
    private final Map<Key, Entry> entries = new HashMap<>();
    private final Clock clock;

    DeckersTvLive() { this(Clock.systemUTC()); }
    DeckersTvLive(Clock clock) { this.clock = clock; }

    synchronized void report(int store, UUID device, String output, TvReport report, TvPlayback playlist) {
        Instant time = clock.instant();
        entries.values().removeIf(entry -> !entry.expires().isAfter(time));
        Key key = new Key(store, device, output);
        if (report == null || report.state() == null) return;
        boolean hasSize = report.width() > 0 && report.width() <= 32768
                && report.height() > 0 && report.height() <= 32768;
        int width = hasSize ? report.width() : 0;
        int height = hasSize ? report.height() : 0;
        TvNow current;
        if (report.state() == TvState.PLAYING) {
            int index = report.ad() == null ? -1 : playlist.ads().indexOf(report.ad());
            if (index < 0 || report.revision() != playlist.revision()
                    || report.ad().artwork() != null && !report.photo()) {
                // An edit is in flight. Do not present the next slide as live until the player confirms it.
                entries.remove(key);
                return;
            }
            current = new TvNow(TvState.PLAYING, report.revision(), playlist.ads().get(index),
                    report.photo(), index + 1, playlist.ads().size(), Math.max(0, report.cue()), width, height);
        } else {
            current = new TvNow(report.state(), report.revision(), null, false, 0, 0, 0, width, height);
        }
        entries.put(key, new Entry(current, time.plusSeconds(12)));
    }

    synchronized TvNow current(int store, UUID device, String output) {
        Entry entry = entries.get(new Key(store, device, output));
        return entry == null || !entry.expires().isAfter(clock.instant()) ? null : entry.now();
    }
}
