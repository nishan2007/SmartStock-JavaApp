package services;

import org.junit.jupiter.api.Test;
import services.ServerEmployeeAutoScheduleService.ScheduleEntry;
import services.ServerEmployeeAutoScheduleService.ScheduleWarning;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AutoScheduleFirstLunchTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 7);

    @Test void dateOverridesRoundTripThroughTheLanRequest() throws Exception {
        var overrides = Map.of(DATE, LocalTime.of(11, 45), DATE.plusDays(1), LocalTime.of(12, 15));
        var payload = LanJson.create().toJsonTree(overrides);
        assertEquals(overrides, ServerEmployeeAutoScheduleService.parseFirstLunchStarts(payload));
        assertTrue(ServerEmployeeAutoScheduleService.parseFirstLunchStarts(null).isEmpty());
    }

    @Test void startsAtElevenThirtyByDefaultAndStaggersThreeLunches() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "08:00", "17:00"), shift(2, "08:00", "17:00"), shift(3, "08:00", "17:00")),
                List.of(), EmployeeAutoScheduleService.DEFAULT_FIRST_LUNCH, warnings);
        assertEquals(List.of(LocalTime.of(11, 30), LocalTime.of(12, 15), LocalTime.of(12, 30)),
                lunches.stream().map(ScheduleEntry::lunchStartTime).toList());
        assertTrue(warnings.isEmpty());
    }

    @Test void aLaterStartLetsTwoEmployeesTakeNonoverlappingLunches() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "12:30", "18:00"), shift(2, "08:00", "16:00")),
                List.of(), LocalTime.of(12, 15), warnings);
        assertEquals(List.of(LocalTime.of(12, 30), LocalTime.of(13, 15)),
                lunches.stream().map(ScheduleEntry::lunchStartTime).toList());
        assertTrue(warnings.get(0).message().contains("12:15"));
    }

    @Test void usesTwoAtLunchDuringRushOnlyWhenTheProtectedWindowCannotFitEveryone() {
        var warnings = new ArrayList<ScheduleWarning>();
        var staff = List.of(shift(1, "11:45", "12:45"), shift(2, "11:45", "12:45"),
                shift(3, "11:45", "12:45"), shift(4, "11:45", "12:45"));
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE, staff, List.of(), LocalTime.of(11, 45), 2, warnings);
        assertEquals(2, lunches.stream().filter(entry -> entry.lunchStartTime().equals(LocalTime.of(11, 45))).count());
        assertTrue(lunches.stream().allMatch(entry -> entry.lunchDurationMinutes() == 30));
        assertNull(ServerEmployeeAutoScheduleService.firstLunchCoverageGap(lunches, 2));
        assertTrue(warnings.stream().anyMatch(warning -> warning.message().contains("noon rush")));

        var understaffed = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE, staff.subList(0, 3),
                List.of(), LocalTime.of(11, 45), 2, new ArrayList<>());
        assertTrue(understaffed.stream().allMatch(entry -> entry.lunchStartTime() == null));
    }

    @Test void respectsAnExistingLunchAndFlagsAShiftThatCannotFitTheNewStart() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "08:00", "12:45")), List.of(existingLunch(2, "12:00", 45)), LocalTime.of(12, 15), warnings);
        assertNull(lunches.get(0).lunchStartTime());
        assertEquals(DATE, warnings.get(0).workDate());
        assertTrue(warnings.get(0).message().contains("12:15"));
    }

    @Test void leavesRoomForAnExistingEarlierLunch() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "08:00", "17:00")), List.of(existingLunch(2, "12:00", 45)), LocalTime.of(12, 15), warnings);
        assertEquals(LocalTime.of(13, 0), lunches.get(0).lunchStartTime());
        assertTrue(warnings.isEmpty());
    }

    @Test void shortensOnlyOneLunchWhenTwoFullLunchesWouldFinishAfterTheCutoff() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "14:15", "17:00"), shift(2, "14:15", "17:00")),
                List.of(), LocalTime.of(14, 0), warnings);
        assertEquals(List.of(45, 30), lunches.stream().map(ScheduleEntry::lunchDurationMinutes).toList());
        assertEquals(LocalTime.of(15, 0), lunches.get(1).lunchStartTime());
        assertEquals(LocalTime.of(15, 30), lunches.get(1).lunchEndTime());
        assertFalse(lunches.get(1).lunchStartTime().isBefore(lunches.get(0).lunchEndTime()));
    }

    @Test void rejectsLateStartsAndCoverageGapsInsteadOfReturningAnUnsafePlan() {
        var warnings = new ArrayList<ScheduleWarning>();
        var late = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "15:05", "17:00"), shift(2, "15:05", "17:00")),
                List.of(), LocalTime.of(14, 0), warnings);
        assertTrue(late.stream().allMatch(lunch -> lunch.lunchStartTime() == null));
        var noCoverage = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "08:00", "12:10"), shift(2, "11:50", "17:00")),
                List.of(), LocalTime.of(11, 30), warnings);
        assertTrue(noCoverage.stream().allMatch(lunch -> lunch.lunchStartTime() == null));
        assertEquals(2, warnings.size());
    }

    @Test void coverageUsesTheSavedDurationInsteadOfAssumingFortyFiveMinutes() {
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "14:30", "17:00")), List.of(existingLunch(2, "14:30", 30)),
                LocalTime.of(14, 0), new ArrayList<>());
        assertEquals(LocalTime.of(15, 0), lunches.get(0).lunchStartTime());
        assertEquals(30, lunches.get(0).lunchDurationMinutes());
    }

    @Test void legacyAssignmentPayloadsKeepFortyFiveMinutes() {
        var gson = LanJson.create();
        var assignment = gson.fromJson("{\"lunchStartTime\":\"14:30\"}", EmployeeScheduleService.Assignment.class);
        assertEquals(LocalTime.of(15, 15), assignment.lunchEndTime());
        var shorter = gson.fromJson("{\"lunchStartTime\":\"14:30\",\"lunchDurationMinutes\":30}", EmployeeScheduleService.Assignment.class);
        assertEquals(LocalTime.of(15, 0), shorter.lunchEndTime());
    }

    @Test void acceptsPerDateStaffingOverridesAsPositiveWholeNumbers() throws Exception {
        var minimums = Map.of(DATE, 2, DATE.plusDays(1), 3);
        var gson = LanJson.create();
        assertEquals(minimums, ServerEmployeeAutoScheduleService.parseMinimumWorkingByDate(gson.toJsonTree(minimums)));
        assertTrue(ServerEmployeeAutoScheduleService.parseMinimumWorkingByDate(null).isEmpty());
        for (var invalid : List.of(0, -1, 1.5, "2", 2147483648L)) {
            assertThrows(java.sql.SQLException.class, () -> ServerEmployeeAutoScheduleService.parseMinimumWorkingByDate(
                    gson.toJsonTree(Map.of(DATE, invalid))));
        }
    }

    @Test void aMinimumOfTwoMakesThreeStaffTakeLunchesOneAtATime() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "08:00", "17:00"), shift(2, "08:00", "17:00"), shift(3, "08:00", "17:00")),
                List.of(), LocalTime.of(11, 30), 2, warnings);
        assertEquals(List.of(LocalTime.of(11, 30), LocalTime.of(12, 15), LocalTime.of(13, 0)),
                lunches.stream().map(ScheduleEntry::lunchStartTime).toList());
        assertTrue(warnings.isEmpty());
        assertNull(ServerEmployeeAutoScheduleService.firstLunchCoverageGap(lunches, 2));
    }

    @Test void flagsTheDayWhenTwoMustKeepWorkingAndOnlyTwoAreScheduled() {
        var warnings = new ArrayList<ScheduleWarning>();
        var lunches = ServerEmployeeAutoScheduleService.assignDailyLunches(DATE,
                List.of(shift(1, "08:00", "17:00"), shift(2, "08:00", "17:00")),
                List.of(), LocalTime.of(11, 30), 2, warnings);
        assertTrue(lunches.stream().allMatch(entry -> entry.lunchStartTime() == null));
        assertTrue(warnings.get(0).message().contains("at least 2 working"));
    }

    @Test void overlappingSavedLunchesCanViolateAStaffingOverride() {
        var day = List.of(existingLunch(1, "12:00", 45), existingLunch(2, "12:10", 30), shift(3, "08:00", "17:00"));
        assertNull(ServerEmployeeAutoScheduleService.firstLunchCoverageGap(day, 1));
        assertEquals(LocalTime.of(12, 10), ServerEmployeeAutoScheduleService.firstLunchCoverageGap(day, 2));
    }

    private static ScheduleEntry existingLunch(int id, String start, int duration) {
        return new ScheduleEntry(id, "Employee " + id, "employee" + id, DATE, null, "Shift",
                LocalTime.of(8, 0), LocalTime.of(17, 0), LocalTime.parse(start), false, duration);
    }

    private static ScheduleEntry shift(int id, String start, String end) {
        return new ScheduleEntry(id, "Employee " + id, "employee" + id, DATE, null, "Shift",
                LocalTime.parse(start), LocalTime.parse(end), null, true);
    }
}
