package services;

import org.junit.jupiter.api.Test;
import services.LanApiClient.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DeckersTvLiveTest {
    private final UUID device = UUID.randomUUID();
    private final TvAd pen = new TvAd(1, "Pen", null, null, null, new BigDecimal("100.00"), null);
    private final TvAd book = new TvAd(2, "Book", "A5", null, null, new BigDecimal("200.00"), "asset");
    private final TvPlayback playlist = new TvPlayback(5, List.of(pen, book), 7);
    private final DeckersTvLive live = new DeckersTvLive();

    @Test void reportsFollowThePlayerAndRemainDeviceAndStoreScoped() {
        var gson = LanJson.create();
        var report = new TvReport(TvState.PLAYING, 7, book, true);
        live.report(1, device, "2", gson.fromJson(gson.toJson(report), TvReport.class), playlist);
        assertEquals(new TvNow(TvState.PLAYING, 7, book, true, 2, 2), live.current(1, device, "2"));
        assertNull(live.current(2, device, "2"));
        assertNull(live.current(1, UUID.randomUUID(), "2"));
        assertNull(live.current(1, device, "3"));
        live.report(1, device, "2", new TvReport(TvState.PAUSED, 7, book, true), playlist);
        assertEquals(new TvNow(TvState.PAUSED, 7, null, false, 0, 0), live.current(1, device, "2"));
    }

    @Test void changedOrUnassignedAdsAreNeverRelayed() {
        live.report(1, device, "2", new TvReport(TvState.PLAYING, 6, pen, false), playlist);
        assertNull(live.current(1, device, "2"));
        var altered = new TvAd(1, "Other product", null, null, null, pen.price(), "other");
        live.report(1, device, "2", new TvReport(TvState.PLAYING, 7, altered, false), playlist);
        assertNull(live.current(1, device, "2"));
        var approved = new TvAd(3, "Approved", null, null, null, BigDecimal.TEN, "image", "ad_square");
        live.report(1, device, "2", new TvReport(TvState.PLAYING, 7, approved, false),
                new TvPlayback(6, List.of(approved), 7));
        assertNull(live.current(1, device, "2"), "Approved artwork requires confirmed image loading");
    }

    @Test void disconnectedPlayersExpire() {
        var clock = new Clock() {
            private Instant time = Instant.EPOCH;
            public Instant instant() { return time; }
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
        };
        var reports = new DeckersTvLive(clock);
        reports.report(1, device, "2", new TvReport(TvState.PLAYING, 7, book, false), playlist);
        assertNotNull(reports.current(1, device, "2"));
        clock.time = Instant.EPOCH.plusSeconds(12);
        assertNull(reports.current(1, device, "2"));
    }

    @Test void theReportedAspectAndCueCanReproduceTheActualDesign() {
        var report = new TvReport(TvState.PLAYING, 7, pen, true, 11, 1080, 1920);
        live.report(1, device, "2", report, playlist);
        var now = live.current(1, device, "2");
        assertEquals(9.0/16, now.aspect());
        assertEquals(11, now.cue());
        assertEquals(playlist.style().lookAt(11), playlist.style().lookAt(now.cue()));
        live.report(1, device, "2", new TvReport(TvState.IDLE, 7, book, true, -1, -2, 1080), playlist);
        var idle = live.current(1, device, "2");
        assertNull(idle.ad());
        assertEquals(16.0/9, idle.aspect());
        assertEquals(0, idle.cue());
        assertFalse(idle.photo());
    }

    @Test void defaultsSupportExistingScreensAndStyleSurvivesLanEncoding() {
        var gson = LanJson.create();
        assertEquals(DeckersTvStyle.DEFAULT, gson.fromJson("{}", DeckersTvStyle.class));
        var style = new DeckersTvStyle(DeckersTvStyle.Design.MIDNIGHT, DeckersTvStyle.Transition.BLOOM,
                DeckersTvStyle.Pace.GENTLE, true, true, "   Explore our collection   ");
        var data = new TvPlayback(6, playlist.ads(), 7, true, style);
        var copy = gson.fromJson(gson.toJson(data), TvPlayback.class);
        assertEquals("Explore our collection", copy.style().caption());
        assertEquals(data, copy);
        assertEquals(data.contentTag(), copy.contentTag());
        assertNotEquals(data.contentTag(), new TvPlayback(6, playlist.ads(), 7).contentTag());
        assertNotEquals(data.contentTag(), new TvPlayback(6, List.of(book, pen), 7, true, style).contentTag());
        var legacy = gson.toJsonTree(playlist).getAsJsonObject();
        legacy.remove("enabled");
        legacy.remove("style");
        assertEquals(playlist, gson.fromJson(legacy, TvPlayback.class));
        assertThrows(IllegalArgumentException.class, () -> new DeckersTvStyle(null, null, null, false, false, "a\nb"));
        assertThrows(IllegalArgumentException.class, () -> new DeckersTvStyle(null, null, null, false, false, "x".repeat(61)));
    }
}
