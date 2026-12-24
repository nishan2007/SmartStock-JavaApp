package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import services.ShiftGreetings.*;

import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static services.ShiftGreetings.Punch.*;

class ShiftGreetingStoreTest {
    @TempDir Path root;
    private final Schedule defaults = ShiftGreetings.defaults();
    private final Event eve = defaults.events().get(0);

    @Test void existingSchedulesGainAnEditableBirthdayCardWithoutChangingTheirEvents() throws Exception {
        Files.writeString(root.resolve("store-3.json"), "{\"revision\":5,\"events\":[]}");
        var store = new ShiftGreetingStore(root);
        Schedule before = store.read(3);
        assertEquals(5, before.revision());
        assertTrue(before.events().isEmpty());
        assertEquals(defaults.birthday(), before.birthday());
        var off = new Birthday(false, new Message("Happy Birthday", "Have a lovely day!"), before.birthday().design());
        var update = new Schedule(5, before.events(), off);
        var saved = store.save(3, update);
        assertEquals(off, new ShiftGreetingStore(root).read(3).birthday());
        assertEquals(saved, store.save(3, update));
        assertThrows(ShiftGreetingStore.Conflict.class, () -> store.save(3, before));
        var bad = new Birthday(true, new Message(" ", "Enjoy!"), off.design());
        assertThrows(IllegalArgumentException.class, () -> store.save(3, new Schedule(6, List.of(), bad)));
        assertTrue(store.currentCard(null, 3, 7, LocalDate.of(2027, 5, 1), CLOCK_IN).isEmpty());
    }

    @Test void birthdayUsesOnlyTheSignedInEmployeesDateAndOnlyOnClockIn() throws Exception {
        String url = System.getProperty("smartstock.greetings.test.jdbc", "");
        org.junit.jupiter.api.Assumptions.assumeTrue(!url.isBlank());
        assertEquals("jdbc:postgresql://127.0.0.1:55487/postgres", url);
        try (var c = DriverManager.getConnection(url, "greetings_test", ""); var sql = c.createStatement()) {
            sql.execute("CREATE TEMP TABLE users(user_id int PRIMARY KEY, date_of_birth date, is_active boolean)");
            sql.execute("""
                    INSERT INTO users VALUES (1, '1990-12-24', TRUE), (2, '1996-05-03', TRUE),
                    (3, NULL, TRUE), (4, '2000-02-29', TRUE), (5, '1996-05-03', FALSE)
                    """);
            var store = new ShiftGreetingStore(root);
            var may = LocalDate.of(2027, 5, 3);
            var expected = new Card(defaults.birthday().message(), defaults.birthday().design());
            assertEquals(expected, store.currentCard(c, 1, 2, may, CLOCK_IN).orElseThrow());
            assertTrue(store.currentCard(c, 1, 2, may, CLOCK_OUT).isEmpty());
            for (int user : List.of(1, 3, 5, 6)) assertTrue(store.currentCard(c, 1, user, may, CLOCK_IN).isEmpty());
            assertEquals(expected, store.currentCard(c, 1, 1, eve.date(), CLOCK_IN).orElseThrow());
            assertEquals(defaults.current(eve.date(), CLOCK_IN), store.currentCard(c, 1, 3, eve.date(), CLOCK_IN));
            assertEquals(defaults.current(eve.date(), CLOCK_OUT), store.currentCard(c, 1, 1, eve.date(), CLOCK_OUT));
            assertEquals(expected, store.currentCard(c, 1, 4, LocalDate.of(2028, 2, 29), CLOCK_IN).orElseThrow());
            assertTrue(store.currentCard(c, 1, 4, LocalDate.of(2027, 2, 28), CLOCK_IN).isEmpty());
            assertTrue(store.currentCard(c, 1, 4, LocalDate.of(2027, 3, 1), CLOCK_IN).isEmpty());
        }
    }

    @Test void matchesChristmasEveAndBoxingDayAtStoreMidnight() {
        Instant midnight = Instant.parse("2027-12-25T04:00:00Z");
        LocalDate day = ShiftGreetings.storeDate(midnight.minusSeconds(1), "America/Guyana");
        assertEquals("Happy Christmas Eve", defaults.current(day, CLOCK_IN).orElseThrow().message().heading());
        assertEquals("Merry Christmas", defaults.current(day, CLOCK_OUT).orElseThrow().message().heading());
        assertTrue(defaults.current(ShiftGreetings.storeDate(midnight, "America/Guyana"), CLOCK_IN).isEmpty());
        assertTrue(defaults.current(ShiftGreetings.storeDate(midnight.minusSeconds(1), "UTC"), CLOCK_OUT).isEmpty());
        assertEquals(day, ShiftGreetings.storeDate(midnight.minusSeconds(1), "bad zone"));
        assertEquals("Happy Boxing Day", defaults.current(day.plusDays(2), CLOCK_IN).orElseThrow().message().heading());
        assertEquals("Thank you", defaults.current(day.plusDays(2), CLOCK_OUT).orElseThrow().message().heading());
        assertTrue(defaults.current(day.plusDays(3), CLOCK_IN).isEmpty());
        assertTrue(defaults.current(day.minusMonths(1), CLOCK_IN).isEmpty());
    }

    @Test void switchesToNewYearsDayAtStoreMidnightEveryYear() throws Exception {
        defaults.validate();
        var store = new ShiftGreetingStore(root);
        var schedule = store.save(1, defaults);
        assertEquals(schedule, store.read(1));
        for (int year : List.of(2027, 2028, 2029)) {
            Instant midnight = Instant.parse(year + "-01-01T04:00:00Z");
            var eveDate = ShiftGreetings.storeDate(midnight.minusSeconds(1), "America/Guyana");
            var day = ShiftGreetings.storeDate(midnight, "America/Guyana");
            assertEquals("Happy New Year’s Eve", schedule.current(eveDate, CLOCK_IN).orElseThrow().message().heading());
            assertEquals("Happy New Year", schedule.current(day, CLOCK_IN).orElseThrow().message().heading());
            assertEquals("Happy New Year", schedule.current(eveDate, CLOCK_OUT).orElseThrow().message().heading());
            assertEquals("Thank you", schedule.current(day, CLOCK_OUT).orElseThrow().message().heading());
            for (Punch punch : Punch.values()) {
                assertTrue(schedule.current(eveDate.minusDays(1), punch).isEmpty());
                assertTrue(schedule.current(day.plusDays(1), punch).isEmpty());
                for (var date : List.of(eveDate, day)) {
                    var design = schedule.current(date, punch).orElseThrow().design();
                    assertEquals(Motion.Fireworks, design.motion());
                    assertEquals(Background.Waterfront, design.background());
                }
            }
        }
    }

    @Test void storeChangesSurviveRestartAndStayLocalToThatStore() throws Exception {
        var store = new ShiftGreetingStore(root);
        assertEquals(defaults, store.read(1));
        LocalDate date = LocalDate.of(2028, 2, 29);
        var event = new Event("Team day", date, false, true, eve.arrival(), null, eve.design());
        var request = new Schedule(0, List.of(event));
        var saved = store.save(1, request);
        assertEquals(saved, new ShiftGreetingStore(root).read(1));
        assertEquals(saved, store.save(1, request));
        assertEquals(defaults, store.read(2));
        assertThrows(ShiftGreetingStore.Conflict.class, () -> store.save(1, defaults));
        assertTrue(saved.current(date, CLOCK_IN).isPresent());
        assertTrue(saved.current(date, CLOCK_OUT).isEmpty());
        assertTrue(saved.current(date.plusYears(4), CLOCK_IN).isEmpty());
        store.save(1, new Schedule(1, List.of()));
        assertTrue(store.read(1).events().isEmpty());
    }

    @Test void rejectsConflictsAndInvalidArtWithoutOverwritingTheLastSave() throws Exception {
        var store = new ShiftGreetingStore(root);
        var overlap = new Event("Special", eve.date().plusYears(1), false, true, null, eve.departure(), eve.design());
        assertThrows(IllegalArgumentException.class, () -> store.save(2, new Schedule(0, List.of(eve, overlap))));
        var invalid = new Design(Background.Custom, "not-a-picture", Motion.Still, Type.Modern, Accent.Ice, 12);
        var bad = new Event("Bad", eve.date(), true, true, eve.arrival(), null, invalid);
        assertThrows(IllegalArgumentException.class, () -> store.save(2, new Schedule(0, List.of(bad))));
        assertEquals(defaults, store.read(2));
        var off = new Event("Off", eve.date(), true, false, eve.arrival(), null, eve.design());
        assertTrue(store.save(2, new Schedule(0, List.of(off))).current(eve.date(), CLOCK_IN).isEmpty());
    }
}
