package ui.screens;

import services.LanApiClient.DrawerCountDraft;
import services.LanApiClient.DrawerDraftRequest;
import ui.helpers.SessionDataCache;
import ui.helpers.UiTaskRunner;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/** One register's pending edits survive disposal of the Swing screen. Access on the EDT. */
final class DrawerDraftBuffer {
    interface Writer {
        DrawerCountDraft save(DrawerDraftRequest request) throws Exception;
    }

    private static String key(long id) { return "balance-draw-draft:" + id + ":"; }

    static DrawerDraftBuffer forSession(long id) {
        return SessionDataCache.get(key(id), DrawerDraftBuffer.class, Duration.ofDays(1))
                .map(SessionDataCache.CachedValue::value).orElseGet(() -> {
                    var buffer = new DrawerDraftBuffer();
                    SessionDataCache.put(key(id), buffer);
                    return buffer;
                });
    }

    static void clear(long id) { SessionDataCache.invalidate(key(id)); }

    DrawerDraftRequest local;
    private CompletableFuture<DrawerCountDraft> writing;

    CompletableFuture<DrawerCountDraft> writing() { return writing; }

    // Serialize saves across quick navigation and carry the acknowledged revision forward.
    CompletableFuture<DrawerCountDraft> save(DrawerDraftRequest request, Writer writer) {
        local = request;
        var previous = writing;
        writing = UiTaskRunner.supplyAsync(() -> {
            int revision = request.expectedRevision();
            if (previous != null) {
                var saved = previous.join();
                revision = Math.max(revision, saved.revisionNo());
            }
            return writer.save(new DrawerDraftRequest(request.sessionId(), revision, request.eventType(),
                    request.denominationCounts(), request.floatCounts(), request.countedCash(), request.floatTotal(),
                    request.cashInHand(), request.complete(), request.reason(), request.overseasDenominationCounts()));
        });
        return writing;
    }

    void finished(CompletableFuture<DrawerCountDraft> task) {
        if (writing == task) writing = null;
    }
}
