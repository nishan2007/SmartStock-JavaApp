package services;

import com.google.gson.Gson;
import data.EnvironmentProfile;
import services.ShiftGreetings.Schedule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Only the store server reads and writes the active profile's greeting schedules. */
final class ShiftGreetingStore {
    private static final Gson JSON = LanJson.create();
    private final Path root;

    ShiftGreetingStore(Path root) { this.root = root; }

    private static final class Local {
        static final ShiftGreetingStore INSTANCE =
                new ShiftGreetingStore(EnvironmentProfile.active().file("shift-greetings"));
    }

    static ShiftGreetingStore current() { return Local.INSTANCE; }

    private Path path(int location) { return root.resolve("store-" + location + ".json"); }

    synchronized Schedule read(int location) throws IOException {
        Path file = path(location);
        if (Files.notExists(file)) return ShiftGreetings.defaults();
        Schedule result = JSON.fromJson(Files.readString(file), Schedule.class);
        if (result == null || result.events() == null) throw new IOException("Invalid greeting schedule.");
        return result;
    }

    Optional<ShiftGreetings.Card> currentCard(Connection connection, int location, int userId, LocalDate today,
                                              ShiftGreetings.Punch punch) throws IOException, SQLException {
        Schedule schedule = read(location);
        var birthday = schedule.birthday();
        if (punch == ShiftGreetings.Punch.CLOCK_IN && birthday.enabled()) {
            // Resolve the match on the server. The register receives only the selected card.
            try (var ps = connection.prepareStatement("""
                    SELECT 1 FROM users WHERE user_id = ? AND is_active = TRUE
                      AND EXTRACT(MONTH FROM date_of_birth) = ?
                      AND EXTRACT(DAY FROM date_of_birth) = ?
                    """)) {
                ps.setInt(1, userId);
                ps.setInt(2, today.getMonthValue());
                ps.setInt(3, today.getDayOfMonth());
                try (var rs = ps.executeQuery()) {
                    if (rs.next()) return Optional.of(new ShiftGreetings.Card(birthday.message(), birthday.design()));
                }
            }
        }
        return schedule.current(today, punch);
    }

    synchronized Schedule save(int location, Schedule request) throws IOException {
        if (request == null) throw new IllegalArgumentException("Missing greeting schedule.");
        request.validate();
        Schedule current = read(location);
        if (current.revision() != request.revision()) {
            if (current.revision() == request.revision() + 1 && current.events().equals(request.events())
                    && current.birthday().equals(request.birthday())) return current;
            throw new Conflict();
        }
        var saved = new Schedule(current.revision() + 1, List.copyOf(request.events()), request.birthday());
        byte[] bytes = JSON.toJson(saved).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 1_800_000) throw new IllegalArgumentException("Reduce the number of custom backgrounds.");
        Files.createDirectories(root);
        Path temp = Files.createTempFile(root, "greetings-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, path(location), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
        return saved;
    }

    static final class Conflict extends IOException {
        Conflict() { super("Another manager changed the schedule. Reopen the editor before saving."); }
    }
}
