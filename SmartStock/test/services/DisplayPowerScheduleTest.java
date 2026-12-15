package services;

import org.junit.jupiter.api.Test;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;

class DisplayPowerScheduleTest {
    @Test void defaultScheduleTurnsOnAtSevenAndOffAtFiveThirty() {
        var schedule = DisplayPowerSchedule.DEFAULT;
        assertEquals("07:00", schedule.onTime());
        assertEquals("17:30", schedule.offTime());
        assertTrue(schedule.isOffAt(LocalTime.MIDNIGHT));
        assertTrue(schedule.isOffAt(LocalTime.of(6, 59)));
        assertFalse(schedule.isOffAt(LocalTime.of(7, 0)));
        assertFalse(schedule.isOffAt(LocalTime.of(17, 29)));
        assertTrue(schedule.isOffAt(LocalTime.of(17, 30)));
    }

    @Test void supportsOnHoursThatSpanMidnight() {
        var schedule = DisplayPowerSchedule.parse("19:00", "07:00");
        assertFalse(schedule.isOffAt(LocalTime.MIDNIGHT));
        assertTrue(schedule.isOffAt(LocalTime.of(7, 0)));
        assertFalse(schedule.isOffAt(LocalTime.of(19, 0)));
    }

    @Test void rejectsInvalidAndEqualTimes() {
        assertThrows(IllegalArgumentException.class, () -> DisplayPowerSchedule.parse("07:00", "24:00"));
        assertThrows(IllegalArgumentException.class, () -> DisplayPowerSchedule.parse("07:00", "07:00"));
        assertThrows(IllegalArgumentException.class, () -> new DisplayPowerSchedule(-1, 1440));
    }

    @Test void displayClientsDecodeStoreSettingsAndAcceptOlderQueueResponses() {
        var json = LanJson.create();
        String queue = "\"queue\":{\"rows\":[],\"timezone\":\"America/Guyana\"}";
        var update = json.fromJson("{" + queue + ",\"displaySchedule\":{\"onMinute\":480,\"offMinute\":1080}}",
                LanApiClient.DisplayWorkQueueSnapshot.class);
        assertEquals(DisplayPowerSchedule.parse("08:00", "18:00"), update.displaySchedule());
        assertEquals("America/Guyana", update.queue().timezone());
        assertNull(json.fromJson("{" + queue + "}", LanApiClient.DisplayWorkQueueSnapshot.class).displaySchedule());
    }
}
