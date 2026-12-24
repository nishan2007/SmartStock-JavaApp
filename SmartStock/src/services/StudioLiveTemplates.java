package services;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.concurrent.*;

/** Ephemeral editor state. No filesystem, backup, record or template writes. */
final class StudioLiveTemplates {
    static final long TIMEOUT = 30_000;
    private static final int MAX_CHARS = 14 * 1024 * 1024;
    record Key(String kind, int store, UUID template, int badgeLocation) {}
    record Editor(UUID session, UUID window) {}
    private record Value(long version, String data) {}
    private static final class Room {
        final UUID epoch = UUID.randomUUID();
        final Map<Editor, Long> seen = new HashMap<>();
        final Map<String, Value> values = new HashMap<>();
        long version;
        int chars;
    }
    private final Map<Key, Room> rooms = new HashMap<>();

    static final StudioLiveTemplates LIVE = new StudioLiveTemplates();
    static {
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Studio live template expiry");
            t.setDaemon(true);
            return t;
        }).scheduleWithFixedDelay(() -> LIVE.expire(System.currentTimeMillis()), 5, 5, TimeUnit.SECONDS);
    }

    synchronized void logout(UUID session) {
        rooms.values().removeIf(room -> {
            room.seen.keySet().removeIf(editor -> editor.session().equals(session));
            return room.seen.isEmpty();
        });
    }

    synchronized void expire(long now) {
        rooms.values().removeIf(room -> {
            room.seen.values().removeIf(last -> now - last >= TIMEOUT);
            return room.seen.isEmpty();
        });
    }

    synchronized JsonObject exchange(Key key, Editor editor, JsonObject body, long now) {
        expire(now);
        Room room = rooms.get(key);
        JsonObject out = new JsonObject();
        String action = body.get("action").getAsString();
        if ("LIVE_LEAVE".equals(action)) {
            if (room != null && room.seen.remove(editor) != null && room.seen.isEmpty()) rooms.remove(key);
            return out;
        }
        boolean join = "LIVE_JOIN".equals(action);
        if (!join && (room == null || !room.seen.containsKey(editor)
                || !room.epoch.toString().equals(body.get("epoch").getAsString()))) {
            out.addProperty("expired", true);
            return out;
        }
        long since = join ? 0 : body.get("version").getAsLong();
        if (room == null) {
            if (rooms.size() >= 128) throw new IllegalArgumentException("Too many open templates.");
            room = new Room();
        }
        if (room.seen.size() >= 64 && !room.seen.containsKey(editor))
            throw new IllegalArgumentException("Too many editors.");
        if (since < 0 || since > room.version) throw new IllegalArgumentException("Invalid live version.");
        // Only the first opener seeds the room. Concurrent writers rebase before retrying.
        boolean accepted = since == room.version;
        if (accepted && body.has("changes")) {
            var changes = body.getAsJsonObject("changes");
            var next = new HashMap<>(room.values);
            int size = room.chars;
            for (var entry : changes.entrySet()) {
                String name = entry.getKey();
                if (name.length() > 240 || !entry.getValue().isJsonPrimitive()
                        || !entry.getValue().getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("Invalid live field.");
                String data = entry.getValue().getAsString();
                Value old = next.put(name, new Value(room.version + 1, data));
                size += data.length() - (old == null ? 0 : old.data.length());
            }
            if (next.size() > 2048 || size > MAX_CHARS ||
                    rooms.values().stream().mapToLong(r -> r.chars).sum() - room.chars + size > 64L * 1024 * 1024)
                throw new IllegalArgumentException("Live template exceeds memory limit.");
            room.values.putAll(next);
            room.chars = size;
            room.version++;
        }
        if (room.version == 0) throw new IllegalArgumentException("Missing opening state.");
        rooms.put(key, room);
        room.seen.put(editor, now);
        JsonObject delta = new JsonObject();
        if (!accepted) room.values.forEach((name, v) -> {
            if (v.version > since) delta.addProperty(name, v.data);
        });
        out.add("changes", delta);
        out.addProperty("accepted", accepted);
        out.addProperty("epoch", room.epoch.toString());
        out.addProperty("version", room.version);
        out.addProperty("editors", room.seen.size());
        return out;
    }
}
