package services;

import data.DB;
import services.ServerEmployeeScheduleService.Employee;
import services.ServerEmployeeScheduleService.Shift;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.random.RandomGenerator;

public final class ServerEmployeeAutoScheduleService {
    private static final int TARGET_WORK_DAYS = 6;
    private static final int MIN_DAILY_STAFF = 2;
    private static final int HISTORY_WEEKS = 4;
    private static final LocalTime DEFAULT_FIRST_LUNCH = EmployeeAutoScheduleService.DEFAULT_FIRST_LUNCH;
    private static final LocalTime PREFERRED_LUNCH_END = EmployeeAutoScheduleService.LAST_FIRST_LUNCH;
    private static final LocalTime LAST_LUNCH_START = LocalTime.of(15, 0);
    private static final LocalTime LAST_LUNCH_END = LocalTime.of(15, 30);
    private static final LocalTime LUNCH_RUSH_START = LocalTime.NOON;
    private static final LocalTime LUNCH_RUSH_END = LocalTime.of(12, 15);
    private static final int LUNCH_MINUTES = EmployeeScheduleService.LUNCH_DURATION_MINUTES;
    private static final int SHORT_LUNCH_MINUTES = EmployeeScheduleService.SHORT_LUNCH_DURATION_MINUTES;
    private static final int LUNCH_SLOT_MINUTES = 15;
    private static final int LUNCH_SEARCH_LIMIT = 50_000;
    private static final int DEFAULT_MINIMUM_WORKING = EmployeeAutoScheduleService.DEFAULT_MINIMUM_WORKING_DURING_LUNCH;
    private static final ThreadLocal<RequestContext> REQUEST_CONTEXT = new ThreadLocal<>();

    public enum WarningLevel { INFO, WARNING }

    public record ScheduleWarning(WarningLevel level, LocalDate workDate, Integer userId, String message) {
    }

    public record ScheduleEntry(int userId, String displayName, String username, LocalDate workDate,
                                UUID shiftId, String shiftName, LocalTime shiftStartTime,
                                LocalTime shiftEndTime, LocalTime lunchStartTime, boolean proposed, Integer lunchDurationMinutes) {
        public ScheduleEntry { if (lunchDurationMinutes == null) lunchDurationMinutes = LUNCH_MINUTES; }
        public ScheduleEntry(int userId, String displayName, String username, LocalDate workDate,
                             UUID shiftId, String shiftName, LocalTime shiftStartTime, LocalTime shiftEndTime,
                             LocalTime lunchStartTime, boolean proposed) {
            this(userId, displayName, username, workDate, shiftId, shiftName, shiftStartTime, shiftEndTime,
                    lunchStartTime, proposed, LUNCH_MINUTES);
        }
        public LocalTime lunchEndTime() { return lunchStartTime == null ? null : lunchStartTime.plusMinutes(lunchDurationMinutes); }
    }

    public record DailyCoverage(LocalDate workDate, int existingCount, int proposedCount,
                                int totalCount, Map<String, Integer> shiftCounts,
                                int minimumWorkingDuringLunch, boolean lunchCoverageBlocked, LocalTime firstLunch,
                                boolean lunchSettingsChanged) {
    }

    public record AutoScheduleProposal(UUID proposalId, int locationId,
                                       LocalDate periodStart, LocalDate periodEnd,
                                       LocalDate fingerprintStart, LocalDate fingerprintEnd,
                                       Instant generatedAt, String assignmentFingerprint,
                                       List<ScheduleEntry> entries, List<DailyCoverage> dailyCoverage,
                                       List<ScheduleWarning> warnings) {
        public List<ScheduleEntry> proposedEntries() {
            return entries.stream().filter(ScheduleEntry::proposed).toList();
        }
    }

    private record AssignmentRow(int locationId, int userId, String displayName, String username,
                                 LocalDate workDate, UUID shiftId, String shiftName,
                                 LocalTime shiftStart, LocalTime shiftEnd, LocalTime lunchStart,
                                 int lunchDurationMinutes, LocalTime dayFirstLunch, Integer dayMinimumWorking, Timestamp updatedAt) {
        ScheduleEntry toEntry() {
            return new ScheduleEntry(userId, displayName, username, workDate, shiftId, shiftName, shiftStart,
                    shiftEnd, lunchStart, false, lunchDurationMinutes);
        }
    }

    private record AssignmentKey(int userId, LocalDate workDate) {
    }

    private record LunchSlot(int start, int units) { }

    static final class LunchReplanConflict extends SQLException {
        LunchReplanConflict(int minimumWorking) {
            super("The employee could not be removed. The remaining lunches cannot finish by 3:30 PM while keeping at least "
                    + minimumWorking + " on duty. Adjust the shifts or add coverage and try again.");
        }

        LunchReplanConflict(String store, LunchReplanConflict cause) {
            super("The employee could not be reassigned. " + store + " cannot meet its lunch coverage settings. "
                    + "Adjust the shifts or add coverage and try again.", cause);
        }
    }

    private static final class EmployeeState {
        final Employee employee;
        final Set<LocalDate> assignedDates = new HashSet<>();
        final Map<UUID, Integer> shiftCounts = new HashMap<>();
        final EnumMap<DayOfWeek, Integer> historicalOffDays = new EnumMap<>(DayOfWeek.class);
        int historicalLunchMinutes;
        int historicalLunchCount;

        EmployeeState(Employee employee) {
            this.employee = employee;
            for (DayOfWeek day : DayOfWeek.values()) historicalOffDays.put(day, 0);
        }

        int workDays() {
            return assignedDates.size();
        }

        int averageLunchMinutes() {
            return historicalLunchCount == 0 ? 12 * 60 + 30 : historicalLunchMinutes / historicalLunchCount;
        }
    }

    private ServerEmployeeAutoScheduleService() {
    }

    public static void bindRequest(int userId,int locationId,String displayName,Set<String>permissions){REQUEST_CONTEXT.set(new RequestContext(userId,locationId,displayName,permissions==null?Set.of():Set.copyOf(permissions)));}
    public static void clearRequest(){REQUEST_CONTEXT.remove();}
    private static RequestContext request(){RequestContext c=REQUEST_CONTEXT.get();if(c==null)throw new IllegalStateException("Server automatic schedule request context is missing.");return c;}

    public static AutoScheduleProposal generate(int locationId, LocalDate requestedWeekStart) throws SQLException {
        return generate(locationId, requestedWeekStart, new SplittableRandom());
    }

    public static AutoScheduleProposal generate(int locationId, LocalDate requestedWeekStart,
                                                RandomGenerator random) throws SQLException {
        LocalDate weekStart = requestedWeekStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return generateRange(locationId, weekStart, weekStart.plusDays(6), random);
    }

    public static AutoScheduleProposal generateRange(int locationId, LocalDate periodStart,
                                                     LocalDate periodEnd) throws SQLException {
        return generateRange(locationId, periodStart, periodEnd, new SplittableRandom());
    }

    public static AutoScheduleProposal generateRange(int locationId, LocalDate periodStart,
                                                     LocalDate periodEnd,
                                                     Set<Integer> includedEmployeeIds) throws SQLException {
        return generateRange(locationId, periodStart, periodEnd, includedEmployeeIds, new SplittableRandom());
    }

    public static AutoScheduleProposal generateRange(int locationId, LocalDate requestedStart,
                                                     LocalDate requestedEnd,
                                                     RandomGenerator random) throws SQLException {
        return generateRange(locationId, requestedStart, requestedEnd, null, random);
    }

    public static AutoScheduleProposal generateRange(int locationId, LocalDate requestedStart,
                                                     LocalDate requestedEnd,
                                                     Set<Integer> includedEmployeeIds,
                                                     RandomGenerator random) throws SQLException {
        return generateRange(locationId, requestedStart, requestedEnd, includedEmployeeIds, Map.of(), Map.of(), random);
    }

    public static AutoScheduleProposal generateRangeWithLunchSettings(int locationId, LocalDate start, LocalDate end,
            Set<Integer> employees, Map<LocalDate, LocalTime> firstLunchStarts, Map<LocalDate, Integer> minimumWorkingByDate) throws SQLException {
        return generateRange(locationId, start, end, employees, firstLunchStarts, minimumWorkingByDate, new SplittableRandom());
    }

    static Map<LocalDate, LocalTime> parseFirstLunchStarts(com.google.gson.JsonElement value) throws SQLException {
        if (value == null || value.isJsonNull()) return Map.of();
        if (!value.isJsonObject()) throw new SQLException("Enter first lunch times by date.");
        Map<LocalDate, LocalTime> starts = new HashMap<>();
        for (var entry : value.getAsJsonObject().entrySet()) {
            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) {
                throw new SQLException("Enter a valid first lunch time for each adjusted date.");
            }
            try {
                starts.put(LocalDate.parse(entry.getKey()), LocalTime.parse(entry.getValue().getAsString()));
            } catch (java.time.format.DateTimeParseException ex) {
                throw new SQLException("Enter a valid date and first lunch time.", ex);
            }
        }
        return starts;
    }

    static Map<LocalDate, Integer> parseMinimumWorkingByDate(com.google.gson.JsonElement value) throws SQLException {
        if (value == null || value.isJsonNull()) return Map.of();
        if (!value.isJsonObject()) throw new SQLException("Enter the minimum number working during lunch by date.");
        Map<LocalDate, Integer> minimums = new HashMap<>();
        for (var entry : value.getAsJsonObject().entrySet()) {
            var count = entry.getValue();
            if (!count.isJsonPrimitive() || !count.getAsJsonPrimitive().isNumber()) {
                throw new SQLException("Enter a whole number for the minimum working during lunch.");
            }
            try {
                int minimum = count.getAsBigDecimal().intValueExact();
                if (minimum < 1) throw new SQLException("At least one employee must stay working during lunch.");
                minimums.put(LocalDate.parse(entry.getKey()), minimum);
            } catch (ArithmeticException | IllegalArgumentException | java.time.format.DateTimeParseException ex) {
                throw new SQLException("Enter a valid date and positive whole number for the lunch staffing minimum.", ex);
            }
        }
        return minimums;
    }

    private static AutoScheduleProposal generateRange(int locationId, LocalDate requestedStart, LocalDate requestedEnd,
                                                       Set<Integer> includedEmployeeIds,
                                                       Map<LocalDate, LocalTime> firstLunchStarts,
                                                       Map<LocalDate, Integer> minimumWorkingByDate,
                                                       RandomGenerator random) throws SQLException {
        requireLocationEditAccess(locationId);
        Objects.requireNonNull(requestedStart, "periodStart");
        Objects.requireNonNull(requestedEnd, "periodEnd");
        Objects.requireNonNull(random, "random");
        if (requestedEnd.isBefore(requestedStart)) throw new SQLException("Schedule period end cannot be before its start.");
        for (var entry : firstLunchStarts.entrySet()) {
            LocalDate date = entry.getKey();
            LocalTime time = entry.getValue();
            if (date.isBefore(requestedStart) || date.isAfter(requestedEnd)) {
                throw new SQLException("First lunch dates must be within the schedule period.");
            }
            if (time.isBefore(DEFAULT_FIRST_LUNCH) || time.isAfter(PREFERRED_LUNCH_END)
                    || time.getMinute() % 15 != 0 || time.getSecond() != 0 || time.getNano() != 0) {
                throw new SQLException("First lunch must be in 15-minute increments from 11:30 AM to 2:00 PM.");
            }
        }
        for (var entry : minimumWorkingByDate.entrySet()) {
            LocalDate date = entry.getKey();
            if (date.isBefore(requestedStart) || date.isAfter(requestedEnd) || entry.getValue() < 1) {
                throw new SQLException("Lunch staffing minimums must be positive and within the schedule period.");
            }
        }
        Set<Integer> selectedEmployeeIds = includedEmployeeIds == null
                ? null : Set.copyOf(includedEmployeeIds);
        LocalDate fingerprintStart = requestedStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate fingerprintEnd = requestedEnd.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        String before;
        try (Connection conn = DB.getConnection()) {
            ServerEmployeeScheduleService.ensureSchema(conn);
            before = assignmentFingerprint(conn, fingerprintStart, fingerprintEnd);
        }
        List<ScheduleEntry> entries = new ArrayList<>();
        List<DailyCoverage> coverage = new ArrayList<>();
        List<ScheduleWarning> warnings = new ArrayList<>();
        for (LocalDate week = fingerprintStart; !week.isAfter(fingerprintEnd); week = week.plusWeeks(1)) {
            AutoScheduleProposal weekly = generateSingleWeek(locationId, week, selectedEmployeeIds,
                    firstLunchStarts, minimumWorkingByDate, random);
            weekly.entries().stream()
                    .filter(entry -> !entry.workDate().isBefore(requestedStart) && !entry.workDate().isAfter(requestedEnd))
                    .forEach(entries::add);
            weekly.dailyCoverage().stream()
                    .filter(day -> !day.workDate().isBefore(requestedStart) && !day.workDate().isAfter(requestedEnd))
                    .forEach(coverage::add);
            weekly.warnings().stream()
                    .filter(warning -> warning.workDate() == null
                            || (!warning.workDate().isBefore(requestedStart) && !warning.workDate().isAfter(requestedEnd)))
                    .forEach(warnings::add);
        }
        String after;
        try (Connection conn = DB.getConnection()) {
            after = assignmentFingerprint(conn, fingerprintStart, fingerprintEnd);
        }
        if (!before.equals(after)) {
            throw new SQLException("The schedule changed while the automatic proposal was being generated. Regenerate it.");
        }
        entries.sort(Comparator.comparing(ScheduleEntry::workDate)
                .thenComparing(entry -> entry.shiftStartTime() == null ? LocalTime.MAX : entry.shiftStartTime())
                .thenComparing(ScheduleEntry::displayName, String.CASE_INSENSITIVE_ORDER));
        coverage.sort(Comparator.comparing(DailyCoverage::workDate));
        return new AutoScheduleProposal(UUID.randomUUID(), locationId, requestedStart, requestedEnd,
                fingerprintStart, fingerprintEnd, Instant.now(), after, List.copyOf(entries),
                List.copyOf(coverage), deduplicateWarnings(warnings));
    }

    private static AutoScheduleProposal generateSingleWeek(int locationId, LocalDate requestedWeekStart,
                                                           Set<Integer> includedEmployeeIds,
                                                           Map<LocalDate, LocalTime> firstLunchStarts,
                                                           Map<LocalDate, Integer> minimumWorkingByDate,
                                                           RandomGenerator random) throws SQLException {
        requireLocationEditAccess(locationId);
        Objects.requireNonNull(random, "random");
        LocalDate weekStart = requestedWeekStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate weekEnd = weekStart.plusDays(6);
        List<Employee> employees = ServerEmployeeScheduleService.loadActiveEmployees(locationId);
        if (includedEmployeeIds != null) {
            employees = employees.stream()
                    .filter(employee -> includedEmployeeIds.contains(employee.userId()))
                    .toList();
        }
        List<Shift> shifts = ServerEmployeeScheduleService.loadShifts(locationId, false);
        List<ScheduleWarning> warnings = new ArrayList<>();
        if (employees.isEmpty()) {
            warnings.add(new ScheduleWarning(WarningLevel.WARNING, null, null,
                    includedEmployeeIds == null
                            ? "This store has no active employees available for automatic scheduling."
                            : "No active employees were selected for automatic scheduling."));
        }
        if (shifts.isEmpty()) {
            warnings.add(new ScheduleWarning(WarningLevel.WARNING, null, null,
                    "This store has no active shifts. Add or reactivate a shift before applying an automatic schedule."));
        }

        try (Connection conn = DB.getConnection()) {
            ServerEmployeeScheduleService.ensureSchema(conn);
            LocalDate today = currentDateForLocation(conn, locationId);
            LocalDate historyStart = weekStart.minusWeeks(HISTORY_WEEKS);
            List<AssignmentRow> historyAndWeek = loadAssignments(conn, historyStart, weekEnd);
            Set<LocalDate> holidayDates = loadHolidayDates(conn, weekStart, weekEnd);
            String fingerprint = assignmentFingerprint(conn, weekStart, weekEnd);

            Map<Integer, EmployeeState> states = new LinkedHashMap<>();
            for (Employee employee : employees) states.put(employee.userId(), new EmployeeState(employee));
            buildHistory(states, historyAndWeek, historyStart, weekStart, shifts);

            List<AssignmentRow> selectedWeekRows = historyAndWeek.stream()
                    .filter(row -> row.locationId() == locationId
                            && !row.workDate().isBefore(weekStart) && !row.workDate().isAfter(weekEnd))
                    .toList();
            Map<LocalDate, List<AssignmentRow>> existingByDay = groupByDay(selectedWeekRows);
            Map<LocalDate, LocalTime> effectiveFirstLunch = new HashMap<>(firstLunchStarts);
            Map<LocalDate, Integer> effectiveMinimum = new HashMap<>(minimumWorkingByDate);
            Set<LocalDate> changedLunchSettings = new HashSet<>();
            existingByDay.forEach((date, day) -> {
                LocalTime savedFirst = day.stream().map(AssignmentRow::dayFirstLunch).filter(Objects::nonNull)
                        .max(LocalTime::compareTo).orElse(DEFAULT_FIRST_LUNCH);
                int savedMinimum = day.stream().map(AssignmentRow::dayMinimumWorking).filter(Objects::nonNull)
                        .max(Integer::compareTo).orElse(DEFAULT_MINIMUM_WORKING);
                effectiveFirstLunch.putIfAbsent(date, savedFirst);
                effectiveMinimum.putIfAbsent(date, savedMinimum);
                if (!effectiveFirstLunch.get(date).equals(savedFirst) || effectiveMinimum.get(date) != savedMinimum) {
                    changedLunchSettings.add(date);
                }
            });
            Map<AssignmentKey, AssignmentRow> anyStoreWeek = new HashMap<>();
            for (AssignmentRow row : historyAndWeek) {
                if (row.workDate().isBefore(weekStart) || row.workDate().isAfter(weekEnd)) continue;
                anyStoreWeek.putIfAbsent(new AssignmentKey(row.userId(), row.workDate()), row);
                EmployeeState state = states.get(row.userId());
                if (state != null) {
                    state.assignedDates.add(row.workDate());
                    matchShift(row, shifts).ifPresent(shift -> state.shiftCounts.merge(shift.shiftId(), 1, Integer::sum));
                }
            }

            Map<LocalDate, List<ScheduleEntry>> proposedByDay = new LinkedHashMap<>();
            for (int day = 0; day < 7; day++) proposedByDay.put(weekStart.plusDays(day), new ArrayList<>());
            Set<AssignmentKey> proposedKeys = new HashSet<>();
            List<LocalDate> generatableDays = new ArrayList<>();
            for (int day = 0; day < 7; day++) {
                LocalDate date = weekStart.plusDays(day);
                if (!date.isBefore(today) && date.getDayOfWeek() != DayOfWeek.SUNDAY
                        && !holidayDates.contains(date)) {
                    generatableDays.add(date);
                }
            }
            if (shifts.isEmpty()) generatableDays.clear();
            if (generatableDays.size() < 7) {
                if (weekStart.isBefore(today)) {
                    warnings.add(new ScheduleWarning(WarningLevel.INFO, null, null,
                            "Past dates in the selected week were preserved and skipped."));
                }
            }
            warnings.add(new ScheduleWarning(WarningLevel.INFO, weekStart.plusDays(6), null,
                    "Sunday is reserved for manual scheduling and was left unchanged."));
            for (LocalDate holidayDate : holidayDates) {
                warnings.add(new ScheduleWarning(WarningLevel.INFO, holidayDate, null,
                        "This store is marked closed for a holiday. Automatic scheduling left the day unchanged."));
            }

            // Coverage is the hard priority. Fill each future day to two people before distributing remaining workdays.
            List<LocalDate> coverageOrder = new ArrayList<>(generatableDays);
            shuffleEqual(coverageOrder, random);
            coverageOrder.sort(Comparator.comparingInt(date -> existingByDay.getOrDefault(date, List.of()).size()));
            for (LocalDate date : coverageOrder) {
                while (dailyCount(date, existingByDay, proposedByDay) < MIN_DAILY_STAFF) {
                    EmployeeState candidate = bestCoverageCandidate(date, states, anyStoreWeek, proposedKeys, random);
                    if (candidate == null) break;
                    addPlaceholder(candidate, date, proposedByDay, proposedKeys);
                }
            }

            // Give every employee up to six total working days across all stores when dates remain available.
            List<EmployeeState> employeeOrder = new ArrayList<>(states.values());
            shuffleEqual(employeeOrder, random);
            employeeOrder.sort(Comparator.comparingInt(EmployeeState::workDays));
            for (EmployeeState state : employeeOrder) {
                while (state.workDays() < TARGET_WORK_DAYS) {
                    LocalDate date = bestFairnessDate(state, generatableDays, existingByDay, proposedByDay,
                            anyStoreWeek, proposedKeys, random);
                    if (date == null) break;
                    addPlaceholder(state, date, proposedByDay, proposedKeys);
                }
            }

            assignShifts(states, shifts, existingByDay, proposedByDay, random);
            assignLunches(states, existingByDay, proposedByDay, effectiveFirstLunch, effectiveMinimum, warnings, random);

            List<ScheduleEntry> entries = new ArrayList<>();
            for (AssignmentRow row : selectedWeekRows) {
                entries.add(row.toEntry());
                if (row.shiftId() == null || row.shiftStart() == null || row.shiftEnd() == null) {
                    warnings.add(new ScheduleWarning(WarningLevel.WARNING, row.workDate(), row.userId(),
                            row.displayName() + " has an existing assignment with no shift. It was preserved."));
                }
                if (row.lunchStart() == null) {
                    warnings.add(new ScheduleWarning(WarningLevel.WARNING, row.workDate(), row.userId(),
                            row.displayName() + " has an existing assignment with no lunch time. It was preserved."));
                }
            }
            proposedByDay.values().forEach(entries::addAll);
            entries.sort(Comparator.comparing(ScheduleEntry::workDate)
                    .thenComparing(entry -> entry.shiftStartTime() == null ? LocalTime.MAX : entry.shiftStartTime())
                    .thenComparing(ScheduleEntry::displayName, String.CASE_INSENSITIVE_ORDER));

            List<DailyCoverage> coverage = buildCoverage(weekStart, today, entries, shifts, holidayDates,
                    effectiveFirstLunch, effectiveMinimum, changedLunchSettings, warnings);
            addEmployeeWarnings(states, weekStart, weekEnd, warnings);
            addCrossStoreAndCoverageWarnings(locationId, weekStart, weekEnd, states, anyStoreWeek,
                    existingByDay, proposedByDay, warnings);

            return new AutoScheduleProposal(UUID.randomUUID(), locationId, weekStart, weekEnd,
                    weekStart, weekEnd, Instant.now(), fingerprint, List.copyOf(entries),
                    List.copyOf(coverage), deduplicateWarnings(warnings));
        }
    }

    public static int apply(Connection conn, AutoScheduleProposal proposal) throws SQLException {
        if (proposal == null) throw new SQLException("Generate an automatic schedule before applying it.");
        requireLocationEditAccess(proposal.locationId());
        List<ScheduleEntry> proposed = proposal.proposedEntries();
        if (proposed.isEmpty() && proposal.dailyCoverage().stream().noneMatch(DailyCoverage::lunchSettingsChanged)) return 0;
        if (proposed.stream().anyMatch(entry -> entry.lunchStartTime() == null)
                || proposal.dailyCoverage().stream().anyMatch(DailyCoverage::lunchCoverageBlocked)) {
            throw new SQLException("Resolve the lunch coverage warnings and regenerate before applying this schedule.");
        }
            ServerEmployeeScheduleService.ensureSchema(conn);
                // Wait for any in-flight manual schedule or shift edit, then prevent a new one from
                // racing the fingerprint check and exact proposal insert below.
                SchedulerWebRevision.lockForWrite(conn);
                String currentFingerprint = assignmentFingerprint(conn, proposal.fingerprintStart(), proposal.fingerprintEnd());
                if (!proposal.assignmentFingerprint().equals(currentFingerprint)) {
                    throw new SQLException("The schedule changed after this preview was generated. Regenerate before applying.");
                }
                Set<LocalDate> holidayDates = loadHolidayDates(conn,
                        proposal.periodStart(), proposal.periodEnd());
                if (proposed.stream().anyMatch(entry -> holidayDates.contains(entry.workDate()))) {
                    throw new SQLException("A day in this proposal was marked as a holiday. Regenerate before applying.");
                }

                Map<UUID, Shift> activeShifts = new HashMap<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT shift_id, location_id, shift_name, start_time, end_time, is_active, display_order
                        FROM employee_schedule_shifts WHERE location_id = ? AND is_active
                        """)) {
                    ps.setInt(1, proposal.locationId());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Shift shift = new Shift(rs.getObject("shift_id", UUID.class), rs.getInt("location_id"),
                                    rs.getString("shift_name"), rs.getTime("start_time").toLocalTime(),
                                    rs.getTime("end_time").toLocalTime(), true, rs.getInt("display_order"));
                            activeShifts.put(shift.shiftId(), shift);
                        }
                    }
                }
                for (ScheduleEntry entry : proposed) {
                    ServerEmployeeScheduleService.validateLunchDuration(entry.lunchDurationMinutes());
                    if (entry.lunchStartTime().isAfter(LAST_LUNCH_START) || entry.lunchEndTime().isAfter(LAST_LUNCH_END)) {
                        throw new SQLException("Regenerate the schedule to apply the current lunch cutoffs.");
                    }
                    Shift shift = activeShifts.get(entry.shiftId());
                    if (shift == null || !shift.name().equals(entry.shiftName())
                            || !shift.startTime().equals(entry.shiftStartTime())
                            || !shift.endTime().equals(entry.shiftEndTime())) {
                        throw new SQLException("A shift changed after this preview was generated. Regenerate before applying.");
                    }
                }

                int inserted = 0;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO employee_schedule_assignments (
                            location_id, user_id, work_date, lunch_start_time, shift_id,
                            shift_name_snapshot, shift_start_time, shift_end_time,
                            created_by_user_id, created_by_name, lunch_duration_minutes
                        )
                        SELECT ?, u.user_id, ?, ?, ?, ?, ?, ?, ?, ?, ?
                        FROM users u
                        WHERE u.user_id = ? AND COALESCE(u.is_active, TRUE)
                          AND (EXISTS (SELECT 1 FROM user_locations ul WHERE ul.user_id = u.user_id AND ul.location_id = ?)
                               OR NOT EXISTS (SELECT 1 FROM user_locations any_ul WHERE any_ul.user_id = u.user_id))
                          AND NOT EXISTS (
                              SELECT 1 FROM employee_schedule_assignments existing
                              WHERE existing.user_id = u.user_id AND existing.work_date = ?
                          )
                        """)) {
                    for (ScheduleEntry entry : proposed) {
                        ps.setInt(1, proposal.locationId());
                        ps.setDate(2, Date.valueOf(entry.workDate()));
                        ps.setTime(3, java.sql.Time.valueOf(entry.lunchStartTime()));
                        ps.setObject(4, entry.shiftId());
                        ps.setString(5, entry.shiftName());
                        ps.setTime(6, java.sql.Time.valueOf(entry.shiftStartTime()));
                        ps.setTime(7, java.sql.Time.valueOf(entry.shiftEndTime()));
                        setCurrentUser(ps, 8, 9);
                        ps.setInt(10, entry.lunchDurationMinutes());
                        ps.setInt(11, entry.userId());
                        ps.setInt(12, proposal.locationId());
                        ps.setDate(13, Date.valueOf(entry.workDate()));
                        int changed = ps.executeUpdate();
                        if (changed != 1) {
                            throw new SQLException("An employee or assignment changed after preview. Regenerate before applying.");
                        }
                        inserted += changed;
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE employee_schedule_assignments SET day_first_lunch = ?, day_minimum_working = ?
                        WHERE location_id = ? AND work_date = ?
                          AND (day_first_lunch IS DISTINCT FROM ? OR day_minimum_working IS DISTINCT FROM ?)
                        """)) {
                    Set<LocalDate> insertedDates = new HashSet<>();
                    proposed.forEach(entry -> insertedDates.add(entry.workDate()));
                    for (DailyCoverage day : proposal.dailyCoverage()) {
                        if (day.firstLunch() == null || !(insertedDates.contains(day.workDate()) || day.lunchSettingsChanged())) continue;
                        ps.setObject(1, day.firstLunch());
                        ps.setInt(2, day.minimumWorkingDuringLunch());
                        ps.setInt(3, proposal.locationId());
                        ps.setObject(4, day.workDate());
                        ps.setObject(5, day.firstLunch());
                        ps.setInt(6, day.minimumWorkingDuringLunch());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return inserted;
    }

    static void replanLunchesAfterRemoval(Connection conn, int locationId, int removedUserId, LocalDate date) throws SQLException {
        replanDayLunches(conn, locationId, date, removedUserId);
    }

    static void replanDayLunches(Connection conn, int locationId, LocalDate date, Integer removedUserId) throws SQLException {
        List<AssignmentRow> day = loadAssignments(conn, date, date).stream().filter(row -> row.locationId() == locationId).toList();
        if (removedUserId != null && day.stream().noneMatch(row -> row.userId() == removedUserId)) return;
        LocalTime firstLunch = day.stream().map(AssignmentRow::dayFirstLunch).filter(Objects::nonNull)
                .max(LocalTime::compareTo).orElse(DEFAULT_FIRST_LUNCH);
        int minimumWorking = day.stream().map(AssignmentRow::dayMinimumWorking).filter(Objects::nonNull)
                .max(Integer::compareTo).orElse(DEFAULT_MINIMUM_WORKING);
        List<ScheduleEntry> remaining = day.stream().filter(row -> removedUserId == null || row.userId() != removedUserId)
                .sorted(Comparator.comparing(AssignmentRow::lunchStart, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparingInt(AssignmentRow::userId))
                .map(row -> new ScheduleEntry(row.userId(), row.displayName(), row.username(), row.workDate(),
                        row.shiftId(), row.shiftName(), row.shiftStart(), row.shiftEnd(), null, true)).toList();
        if (remaining.isEmpty()) return;
        if (remaining.stream().anyMatch(entry -> entry.shiftStartTime() == null || entry.shiftEndTime() == null)) {
            throw new LunchReplanConflict(minimumWorking);
        }
        List<ScheduleEntry> plan = assignDailyLunches(date, remaining, List.of(), firstLunch, minimumWorking, new ArrayList<>());
        if (plan.stream().anyMatch(entry -> entry.lunchStartTime() == null)) throw new LunchReplanConflict(minimumWorking);
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE employee_schedule_assignments SET lunch_start_time = ?, lunch_duration_minutes = ?,
                    day_first_lunch = ?, day_minimum_working = ?
                WHERE location_id = ? AND work_date = ? AND user_id = ?
                  AND (lunch_start_time, lunch_duration_minutes, day_first_lunch, day_minimum_working)
                       IS DISTINCT FROM (?, ?, ?, ?)
                """)) {
            for (ScheduleEntry entry : plan) {
                ps.setObject(1, entry.lunchStartTime());
                ps.setInt(2, entry.lunchDurationMinutes());
                ps.setObject(3, firstLunch);
                ps.setInt(4, minimumWorking);
                ps.setInt(5, locationId);
                ps.setObject(6, date);
                ps.setInt(7, entry.userId());
                ps.setObject(8, entry.lunchStartTime());
                ps.setInt(9, entry.lunchDurationMinutes());
                ps.setObject(10, firstLunch);
                ps.setInt(11, minimumWorking);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void buildHistory(Map<Integer, EmployeeState> states, List<AssignmentRow> rows,
                                     LocalDate historyStart, LocalDate weekStart, List<Shift> shifts) {
        Map<Integer, Set<LocalDate>> historicalDates = new HashMap<>();
        for (AssignmentRow row : rows) {
            if (!row.workDate().isBefore(weekStart)) continue;
            EmployeeState state = states.get(row.userId());
            if (state == null) continue;
            historicalDates.computeIfAbsent(row.userId(), ignored -> new HashSet<>()).add(row.workDate());
            matchShift(row, shifts).ifPresent(shift -> state.shiftCounts.merge(shift.shiftId(), 1, Integer::sum));
            if (row.lunchStart() != null) {
                state.historicalLunchMinutes += row.lunchStart().getHour() * 60 + row.lunchStart().getMinute();
                state.historicalLunchCount++;
            }
        }
        for (EmployeeState state : states.values()) {
            Set<LocalDate> worked = historicalDates.getOrDefault(state.employee.userId(), Set.of());
            for (LocalDate date = historyStart; date.isBefore(weekStart); date = date.plusDays(1)) {
                if (!worked.contains(date)) state.historicalOffDays.merge(date.getDayOfWeek(), 1, Integer::sum);
            }
        }
    }

    private static EmployeeState bestCoverageCandidate(LocalDate date, Map<Integer, EmployeeState> states,
                                                        Map<AssignmentKey, AssignmentRow> anyStoreWeek,
                                                        Set<AssignmentKey> proposedKeys, RandomGenerator random) {
        List<EmployeeState> candidates = states.values().stream()
                .filter(state -> isAvailable(state.employee.userId(), date, anyStoreWeek, proposedKeys))
                .collect(ArrayList::new, ArrayList::add, ArrayList::addAll);
        shuffleEqual(candidates, random);
        candidates.sort(Comparator.comparingInt(EmployeeState::workDays)
                .thenComparingInt(state -> -state.historicalOffDays.getOrDefault(date.getDayOfWeek(), 0)));
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private static LocalDate bestFairnessDate(EmployeeState state, List<LocalDate> days,
                                              Map<LocalDate, List<AssignmentRow>> existingByDay,
                                              Map<LocalDate, List<ScheduleEntry>> proposedByDay,
                                              Map<AssignmentKey, AssignmentRow> anyStoreWeek,
                                              Set<AssignmentKey> proposedKeys, RandomGenerator random) {
        List<LocalDate> candidates = days.stream()
                .filter(date -> isAvailable(state.employee.userId(), date, anyStoreWeek, proposedKeys))
                .collect(ArrayList::new, ArrayList::add, ArrayList::addAll);
        shuffleEqual(candidates, random);
        candidates.sort(Comparator
                .comparingInt((LocalDate date) -> dailyCount(date, existingByDay, proposedByDay))
                .thenComparingInt(date -> -state.historicalOffDays.getOrDefault(date.getDayOfWeek(), 0)));
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private static void addPlaceholder(EmployeeState state, LocalDate date,
                                       Map<LocalDate, List<ScheduleEntry>> proposedByDay,
                                       Set<AssignmentKey> proposedKeys) {
        AssignmentKey key = new AssignmentKey(state.employee.userId(), date);
        proposedKeys.add(key);
        state.assignedDates.add(date);
        proposedByDay.get(date).add(new ScheduleEntry(state.employee.userId(), state.employee.displayName(),
                state.employee.username(), date, null, null, null, null, null, true));
    }

    private static void assignShifts(Map<Integer, EmployeeState> states, List<Shift> shifts,
                                     Map<LocalDate, List<AssignmentRow>> existingByDay,
                                     Map<LocalDate, List<ScheduleEntry>> proposedByDay,
                                     RandomGenerator random) {
        if (shifts.isEmpty()) return;
        for (Map.Entry<LocalDate, List<ScheduleEntry>> dayEntry : proposedByDay.entrySet()) {
            LocalDate date = dayEntry.getKey();
            Map<UUID, Integer> dailyCounts = new HashMap<>();
            for (Shift shift : shifts) dailyCounts.put(shift.shiftId(), 0);
            for (AssignmentRow row : existingByDay.getOrDefault(date, List.of())) {
                if (row.shiftId() != null && dailyCounts.containsKey(row.shiftId())) {
                    dailyCounts.merge(row.shiftId(), 1, Integer::sum);
                }
            }
            List<ScheduleEntry> assigned = new ArrayList<>();
            List<ScheduleEntry> pending = new ArrayList<>(dayEntry.getValue());
            shuffleEqual(pending, random);
            pending.sort(Comparator.comparingInt(entry -> states.get(entry.userId()).shiftCounts.values().stream()
                    .mapToInt(Integer::intValue).sum()));
            for (ScheduleEntry entry : pending) {
                EmployeeState state = states.get(entry.userId());
                List<Shift> options = new ArrayList<>(shifts);
                shuffleEqual(options, random);
                options.sort(Comparator.comparingInt((Shift shift) -> dailyCounts.getOrDefault(shift.shiftId(), 0))
                        .thenComparingInt(shift -> state.shiftCounts.getOrDefault(shift.shiftId(), 0))
                        .thenComparingInt(Shift::displayOrder));
                Shift shift = options.get(0);
                dailyCounts.merge(shift.shiftId(), 1, Integer::sum);
                state.shiftCounts.merge(shift.shiftId(), 1, Integer::sum);
                assigned.add(new ScheduleEntry(entry.userId(), entry.displayName(), entry.username(), date,
                        shift.shiftId(), shift.name(), shift.startTime(), shift.endTime(), null, true));
            }
            dayEntry.setValue(assigned);
        }
    }

    private static void assignLunches(Map<Integer, EmployeeState> states,
                                      Map<LocalDate, List<AssignmentRow>> existingByDay,
                                      Map<LocalDate, List<ScheduleEntry>> proposedByDay,
                                      Map<LocalDate, LocalTime> firstLunchStarts,
                                      Map<LocalDate, Integer> minimumWorkingByDate,
                                      List<ScheduleWarning> warnings, RandomGenerator random) {
        for (Map.Entry<LocalDate, List<ScheduleEntry>> dayEntry : proposedByDay.entrySet()) {
            if (dayEntry.getValue().isEmpty()) continue;
            LocalDate date = dayEntry.getKey();
            LocalTime firstLunch = firstLunchStarts.getOrDefault(date, DEFAULT_FIRST_LUNCH);
            List<ScheduleEntry> pending = new ArrayList<>(dayEntry.getValue());
            shuffleEqual(pending, random);
            pending.sort(Comparator.comparingInt((ScheduleEntry entry) ->
                    states.get(entry.userId()).averageLunchMinutes()).reversed());
            List<ScheduleEntry> existing = existingByDay.getOrDefault(date, List.of()).stream()
                    .map(AssignmentRow::toEntry).toList();
            int minimumWorking = minimumWorkingByDate.getOrDefault(date, DEFAULT_MINIMUM_WORKING);
            dayEntry.setValue(assignDailyLunches(date, pending, existing, firstLunch, minimumWorking, warnings));
        }
    }

    static List<ScheduleEntry> assignDailyLunches(LocalDate date, List<ScheduleEntry> pending,
            List<ScheduleEntry> existing, LocalTime firstLunch, List<ScheduleWarning> warnings) {
        return assignDailyLunches(date, pending, existing, firstLunch, DEFAULT_MINIMUM_WORKING, warnings);
    }

    static List<ScheduleEntry> assignDailyLunches(LocalDate date, List<ScheduleEntry> pending,
            List<ScheduleEntry> existing, LocalTime firstLunch, int minimumWorking, List<ScheduleWarning> warnings) {
        int[] capacity = lunchCapacity(firstLunch, pending, existing, minimumWorking, true);
        int totalStaff = existing.size() + pending.size();
        int spacing = totalStaff - minimumWorking >= 2 ? SHORT_LUNCH_MINUTES : LUNCH_MINUTES;
        List<LocalTime> targets = new ArrayList<>();
        for (int i = 0; i < totalStaff; i++) {
            targets.add(firstLunch.plusMinutes(Math.min((long) i * spacing, minutes(LAST_LUNCH_START) - minutes(firstLunch))));
        }
        for (ScheduleEntry entry : existing) {
            if (entry.lunchStartTime() != null) {
                targets.stream().min(Comparator.comparingInt(time -> Math.abs(minutes(time) - minutes(entry.lunchStartTime()))))
                        .ifPresent(targets::remove);
            }
        }
        List<ScheduleEntry> ordered = new ArrayList<>(pending);
        if (!targets.isEmpty() && targets.get(0).equals(firstLunch) && capacity[0] > 0) {
            for (int index = 0; index < ordered.size(); index++) {
                if (lunchFitsShift(ordered.get(index), firstLunch, LUNCH_MINUTES)) {
                    ordered.add(0, ordered.remove(index));
                    break;
                }
            }
        }
        LunchSlot[] chosen = findLunchPlan(ordered, firstLunch, targets, capacity);
        if (chosen == null && firstLunch.isBefore(LUNCH_RUSH_END)) {
            chosen = findLunchPlan(ordered, firstLunch, targets,
                    lunchCapacity(firstLunch, pending, existing, minimumWorking, false));
            if (chosen != null) warnings.add(new ScheduleWarning(WarningLevel.INFO, date, null,
                    "Lunches overlap during the noon rush to meet the lunch cutoffs and staffing minimum."));
        }
        if (chosen == null) {
            warnings.add(new ScheduleWarning(WarningLevel.WARNING, date, null,
                    "A covered lunch schedule could not be found starting at or after " + firstLunch
                            + " while keeping at least " + minimumWorking + " working. Try an earlier first lunch, revise shifts, or add coverage."));
            return pending;
        }

        List<ScheduleEntry> withLunch = new ArrayList<>();
        for (int index = 0; index < ordered.size(); index++) {
            ScheduleEntry entry = ordered.get(index);
            LunchSlot slot = chosen[index];
            LocalTime lunch = firstLunch.plusMinutes((long) slot.start * LUNCH_SLOT_MINUTES);
            withLunch.add(new ScheduleEntry(entry.userId(), entry.displayName(), entry.username(), date,
                    entry.shiftId(), entry.shiftName(), entry.shiftStartTime(), entry.shiftEndTime(), lunch, true,
                    slot.units * LUNCH_SLOT_MINUTES));
        }
        java.util.stream.Stream.concat(existing.stream(), withLunch.stream()).map(ScheduleEntry::lunchStartTime)
                .filter(Objects::nonNull).min(LocalTime::compareTo)
                .filter(start -> start.isAfter(firstLunch)).ifPresent(start -> warnings.add(
                        new ScheduleWarning(WarningLevel.WARNING, date, null,
                                "The first lunch is at " + start + ". The requested " + firstLunch + " slot was unavailable.")));
        return withLunch;
    }

    private static LunchSlot[] findLunchPlan(List<ScheduleEntry> ordered, LocalTime firstLunch,
                                             List<LocalTime> targets, int[] capacity) {
        List<List<LunchSlot>> options = new ArrayList<>();
        for (int index = 0; index < ordered.size(); index++) {
            options.add(lunchOptions(ordered.get(index), firstLunch, targets.get(index), capacity));
        }
        var chosen = new LunchSlot[ordered.size()];
        int capacityUnits = java.util.Arrays.stream(capacity).sum();
        int minimumShort = Math.max(0, ordered.size() * (LUNCH_MINUTES / LUNCH_SLOT_MINUTES) - capacityUnits);
        int[] remainingSearch = {LUNCH_SEARCH_LIMIT};
        for (int shortened = minimumShort; shortened <= ordered.size() && remainingSearch[0] > 0; shortened++) {
            if (placeLunches(options, capacity, chosen, 0, shortened, remainingSearch, new HashSet<>())) return chosen;
        }
        return null;
    }

    private static List<LunchSlot> lunchOptions(ScheduleEntry entry, LocalTime firstLunch, LocalTime target, int[] capacity) {
        var options = new ArrayList<LunchSlot>();
        for (int duration : new int[]{LUNCH_MINUTES, SHORT_LUNCH_MINUTES}) {
            int units = duration / LUNCH_SLOT_MINUTES;
            for (int i = 0; i + units <= capacity.length; i++) {
                LocalTime start = firstLunch.plusMinutes((long) i * LUNCH_SLOT_MINUTES);
                var slot = new LunchSlot(i, units);
                if (!start.isAfter(LAST_LUNCH_START) && lunchFitsShift(entry, start, duration) && hasCapacity(capacity, slot)) {
                    options.add(slot);
                }
            }
        }
        int targetSlot = (minutes(target) - minutes(firstLunch)) / LUNCH_SLOT_MINUTES;
        options.sort(Comparator.comparingInt(LunchSlot::units).reversed()
                .thenComparingInt(slot -> Math.abs(slot.start - targetSlot)));
        return options;
    }

    private static boolean placeLunches(List<List<LunchSlot>> options, int[] capacity, LunchSlot[] chosen,
                                         int index, int remainingShort, int[] remainingSearch, Set<LunchSearchState> tried) {
        if (index == chosen.length) return true;
        long slots = 0;
        int availableUnits = 0;
        for (int available : capacity) {
            slots = (slots << 2) | available;
            availableUnits += available;
        }
        int pending = chosen.length - index;
        int requiredUnits = pending * (LUNCH_MINUTES / LUNCH_SLOT_MINUTES) - Math.min(pending, remainingShort);
        if (availableUnits < requiredUnits || !tried.add(new LunchSearchState(index, remainingShort, slots))) return false;
        for (LunchSlot slot : options.get(index)) {
            if (--remainingSearch[0] < 0) return false;
            int shortened = slot.units == SHORT_LUNCH_MINUTES / LUNCH_SLOT_MINUTES ? 1 : 0;
            if (shortened > remainingShort || !hasCapacity(capacity, slot)) continue;
            for (int i = slot.start; i < slot.start + slot.units; i++) capacity[i]--;
            chosen[index] = slot;
            if (placeLunches(options, capacity, chosen, index + 1, remainingShort - shortened, remainingSearch, tried)) return true;
            for (int i = slot.start; i < slot.start + slot.units; i++) capacity[i]++;
        }
        return false;
    }

    private record LunchSearchState(int index, int remainingShort, long capacity) { }

    private static boolean hasCapacity(int[] capacity, LunchSlot slot) {
        for (int i = slot.start; i < slot.start + slot.units; i++) {
            if (capacity[i] < 1) return false;
        }
        return true;
    }

    private static int[] lunchCapacity(LocalTime firstLunch, List<ScheduleEntry> pending, List<ScheduleEntry> existing,
                                       int minimumWorking, boolean protectRush) {
        List<ScheduleEntry> staff = new ArrayList<>(pending);
        staff.addAll(existing);
        // Sample at every shift or saved lunch boundary, including times between the proposed 15-minute slots.
        var boundaries = scheduleBoundaries(staff);
        int[] capacity = new int[(minutes(LAST_LUNCH_END) - minutes(firstLunch)) / LUNCH_SLOT_MINUTES];
        for (int i = 0; i < capacity.length; i++) {
            LocalTime start = firstLunch.plusMinutes((long) i * LUNCH_SLOT_MINUTES);
            LocalTime end = start.plusMinutes(LUNCH_SLOT_MINUTES);
            int maxAtLunch = protectRush && start.isBefore(LUNCH_RUSH_END) && end.isAfter(LUNCH_RUSH_START) ? 1 : 2;
            capacity[i] = remainingLunchCapacity(staff, start, minimumWorking, maxAtLunch);
            for (LocalTime boundary : boundaries.subSet(start, false, end, false)) {
                capacity[i] = Math.min(capacity[i], remainingLunchCapacity(staff, boundary, minimumWorking, maxAtLunch));
            }
        }
        return capacity;
    }

    private static int remainingLunchCapacity(List<ScheduleEntry> staff, LocalTime time, int minimumWorking, int maxAtLunch) {
        int onShift = 0;
        int atLunch = 0;
        for (ScheduleEntry entry : staff) {
            if (!contains(entry.shiftStartTime(), entry.shiftEndTime(), time)) continue;
            onShift++;
            if (contains(entry.lunchStartTime(), entry.lunchEndTime(), time)) atLunch++;
        }
        return Math.max(0, Math.min(maxAtLunch - atLunch, onShift - atLunch - minimumWorking));
    }

    private static boolean contains(LocalTime start, LocalTime end, LocalTime time) {
        return start != null && end != null && !time.isBefore(start) && time.isBefore(end);
    }

    private static List<DailyCoverage> buildCoverage(LocalDate weekStart, LocalDate today, List<ScheduleEntry> entries,
                                                     List<Shift> shifts, Set<LocalDate> holidayDates,
                                                     Map<LocalDate, LocalTime> firstLunchByDate,
                                                     Map<LocalDate, Integer> minimumWorkingByDate,
                                                     Set<LocalDate> changedLunchSettings,
                                                     List<ScheduleWarning> warnings) {
        List<DailyCoverage> result = new ArrayList<>();
        for (int day = 0; day < 7; day++) {
            LocalDate date = weekStart.plusDays(day);
            List<ScheduleEntry> dayEntries = entries.stream().filter(entry -> entry.workDate().equals(date)).toList();
            int existing = (int) dayEntries.stream().filter(entry -> !entry.proposed()).count();
            int proposed = dayEntries.size() - existing;
            Map<String, Integer> shiftCounts = new LinkedHashMap<>();
            for (Shift shift : shifts) shiftCounts.put(shift.name(), 0);
            for (ScheduleEntry entry : dayEntries) {
                if (entry.shiftId() != null) shiftCounts.computeIfPresent(entry.shiftName(), (ignored, count) -> count + 1);
            }
            int minimumWorking = minimumWorkingByDate.getOrDefault(date, DEFAULT_MINIMUM_WORKING);
            boolean autoDay = !date.isBefore(today) && date.getDayOfWeek() != DayOfWeek.SUNDAY && !holidayDates.contains(date);
            boolean coverageBlocked = false;
            if (autoDay) {
                LocalTime coverageGap = validateLunchCoverage(date, dayEntries, minimumWorking, warnings);
                coverageBlocked = dayEntries.stream().anyMatch(entry -> entry.proposed() && entry.lunchStartTime() == null)
                        || (minimumWorking > DEFAULT_MINIMUM_WORKING && coverageGap != null);
            }
            result.add(new DailyCoverage(date, existing, proposed, dayEntries.size(), Map.copyOf(shiftCounts),
                    minimumWorking, coverageBlocked, firstLunchByDate.getOrDefault(date, DEFAULT_FIRST_LUNCH),
                    autoDay && changedLunchSettings.contains(date)));
            if (!autoDay) continue;
            if (dayEntries.size() < MIN_DAILY_STAFF) {
                warnings.add(new ScheduleWarning(WarningLevel.WARNING, date, null,
                        "Only " + dayEntries.size() + " employee" + (dayEntries.size() == 1 ? " is" : "s are")
                                + " scheduled; the two-person coverage target is not met."));
            }
            for (Shift shift : shifts) {
                if (dayEntries.stream().noneMatch(entry -> shift.shiftId().equals(entry.shiftId()))) {
                    warnings.add(new ScheduleWarning(WarningLevel.WARNING, date, null,
                            shift.name() + " has no scheduled employee."));
                }
            }
            if (!shiftCounts.isEmpty()) {
                int minimum = shiftCounts.values().stream().mapToInt(Integer::intValue).min().orElse(0);
                int maximum = shiftCounts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
                if (maximum - minimum > 1) {
                    warnings.add(new ScheduleWarning(WarningLevel.WARNING, date, null,
                            "Shift staffing differs by more than one employee. Existing assignments were preserved."));
                }
            }
        }
        return result;
    }

    private static LocalTime validateLunchCoverage(LocalDate date, List<ScheduleEntry> entries,
                                                    int minimumWorking, List<ScheduleWarning> warnings) {
        for (ScheduleEntry entry : entries) {
            if (!entry.proposed() && entry.lunchStartTime() != null
                    && (entry.lunchStartTime().isAfter(LAST_LUNCH_START) || entry.lunchEndTime().isAfter(LAST_LUNCH_END))) {
                warnings.add(new ScheduleWarning(WarningLevel.WARNING, date, entry.userId(),
                        entry.displayName() + " has an existing lunch outside the 3:00 PM start or 3:30 PM end cutoff. Edit that assignment to adjust it."));
            }
        }
        LocalTime gap = firstLunchCoverageGap(entries, minimumWorking);
        if (gap != null) {
            warnings.add(new ScheduleWarning(WarningLevel.WARNING, date, null,
                    "Lunch coverage falls below " + minimumWorking + " working at " + gap
                            + ". Adjust any overlapping saved lunches or add coverage."));
        }
        return gap;
    }

    static LocalTime firstLunchCoverageGap(List<ScheduleEntry> entries, int minimumWorking) {
        for (LocalTime point : scheduleBoundaries(entries)) {
            int working = 0;
            boolean anyoneAtLunch = false;
            for (ScheduleEntry entry : entries) {
                if (!contains(entry.shiftStartTime(), entry.shiftEndTime(), point)) continue;
                if (contains(entry.lunchStartTime(), entry.lunchEndTime(), point)) anyoneAtLunch = true;
                else working++;
            }
            if (anyoneAtLunch && working < minimumWorking) return point;
        }
        return null;
    }

    private static java.util.NavigableSet<LocalTime> scheduleBoundaries(List<ScheduleEntry> staff) {
        var boundaries = new java.util.TreeSet<LocalTime>();
        for (ScheduleEntry entry : staff) {
            java.util.stream.Stream.of(entry.shiftStartTime(), entry.shiftEndTime(), entry.lunchStartTime(), entry.lunchEndTime())
                    .filter(Objects::nonNull).forEach(boundaries::add);
        }
        return boundaries;
    }

    private static void addEmployeeWarnings(Map<Integer, EmployeeState> states, LocalDate weekStart,
                                            LocalDate weekEnd, List<ScheduleWarning> warnings) {
        for (EmployeeState state : states.values()) {
            long workDays = state.assignedDates.stream()
                    .filter(date -> !date.isBefore(weekStart) && !date.isAfter(weekEnd)).count();
            if (workDays >= 7) {
                warnings.add(new ScheduleWarning(WarningLevel.WARNING, null, state.employee.userId(),
                        state.employee.displayName() + " is scheduled all seven days to maintain coverage."));
            } else if (workDays < TARGET_WORK_DAYS) {
                warnings.add(new ScheduleWarning(WarningLevel.WARNING, null, state.employee.userId(),
                        state.employee.displayName() + " has only " + workDays
                                + " working day" + (workDays == 1 ? "" : "s") + " because available dates were limited."));
            }
        }
    }

    private static void addCrossStoreAndCoverageWarnings(int locationId, LocalDate weekStart, LocalDate weekEnd,
                                                         Map<Integer, EmployeeState> states,
                                                         Map<AssignmentKey, AssignmentRow> anyStoreWeek,
                                                         Map<LocalDate, List<AssignmentRow>> existingByDay,
                                                         Map<LocalDate, List<ScheduleEntry>> proposedByDay,
                                                         List<ScheduleWarning> warnings) {
        for (EmployeeState state : states.values()) {
            for (LocalDate date = weekStart; !date.isAfter(weekEnd); date = date.plusDays(1)) {
                AssignmentRow row = anyStoreWeek.get(new AssignmentKey(state.employee.userId(), date));
                if (row != null && row.locationId() != locationId) {
                    warnings.add(new ScheduleWarning(WarningLevel.INFO, date, state.employee.userId(),
                            state.employee.displayName() + " was unavailable because of another-store assignment."));
                }
            }
        }
        for (LocalDate date = weekStart; !date.isAfter(weekEnd); date = date.plusDays(1)) {
            if (dailyCount(date, existingByDay, proposedByDay) < MIN_DAILY_STAFF) {
                // The detailed coverage warning is added by buildCoverage; this keeps the constraint explicit here.
            }
        }
    }

    private static List<ScheduleWarning> deduplicateWarnings(List<ScheduleWarning> warnings) {
        LinkedHashMap<String, ScheduleWarning> unique = new LinkedHashMap<>();
        for (ScheduleWarning warning : warnings) {
            String key = warning.level() + "|" + warning.workDate() + "|" + warning.userId() + "|" + warning.message();
            unique.putIfAbsent(key, warning);
        }
        return List.copyOf(unique.values());
    }

    private static List<AssignmentRow> loadAssignments(Connection conn, LocalDate from, LocalDate to) throws SQLException {
        String sql = """
                SELECT s.location_id, s.user_id, s.work_date, s.shift_id, s.shift_name_snapshot,
                       s.shift_start_time, s.shift_end_time, s.lunch_start_time, s.lunch_duration_minutes,
                       s.day_first_lunch, s.day_minimum_working, s.updated_at,
                       COALESCE(NULLIF(TRIM(u.full_name), ''),
                                NULLIF(TRIM(CONCAT_WS(' ', u.first_name, u.last_name)), ''), u.username) AS display_name,
                       u.username
                FROM employee_schedule_assignments s
                JOIN users u ON u.user_id = s.user_id
                WHERE s.work_date BETWEEN ? AND ?
                ORDER BY s.work_date, s.location_id, s.user_id
                """;
        List<AssignmentRow> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setDate(1, Date.valueOf(from));
            ps.setDate(2, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new AssignmentRow(rs.getInt("location_id"), rs.getInt("user_id"),
                            rs.getString("display_name"), rs.getString("username"),
                            rs.getDate("work_date").toLocalDate(), rs.getObject("shift_id", UUID.class),
                            rs.getString("shift_name_snapshot"), toTime(rs, "shift_start_time"),
                            toTime(rs, "shift_end_time"), toTime(rs, "lunch_start_time"),
                            rs.getInt("lunch_duration_minutes"), toTime(rs, "day_first_lunch"),
                            rs.getObject("day_minimum_working", Integer.class), rs.getTimestamp("updated_at")));
                }
            }
        }
        return rows;
    }

    private static Set<LocalDate> loadHolidayDates(Connection conn,
                                                   LocalDate from, LocalDate to) throws SQLException {
        Set<LocalDate> dates = new HashSet<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT holiday_date
                FROM employee_schedule_holidays
                WHERE holiday_date BETWEEN ? AND ?
                """)) {
            ps.setDate(1, Date.valueOf(from));
            ps.setDate(2, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) dates.add(rs.getDate(1).toLocalDate());
            }
        }
        return dates;
    }

    private static String assignmentFingerprint(Connection conn, LocalDate from, LocalDate to) throws SQLException {
        List<AssignmentRow> rows = loadAssignments(conn, from, to);
        StringBuilder canonical = new StringBuilder("DAY_LUNCH_SETTINGS\n");
        for (AssignmentRow row : rows) {
            canonical.append(row.locationId()).append('|').append(row.userId()).append('|').append(row.workDate())
                    .append('|').append(row.shiftId()).append('|').append(row.shiftName()).append('|')
                    .append(row.shiftStart()).append('|').append(row.shiftEnd()).append('|').append(row.lunchStart())
                    .append('|').append(row.lunchDurationMinutes())
                    .append('|').append(row.dayFirstLunch()).append('|').append(row.dayMinimumWorking())
                    .append('|').append(row.updatedAt() == null ? null : row.updatedAt().toInstant()).append('\n');
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT holiday_date, holiday_id, holiday_name, updated_at
                FROM employee_schedule_holidays
                WHERE holiday_date BETWEEN ? AND ?
                ORDER BY holiday_date
                """)) {
            ps.setDate(1, Date.valueOf(from));
            ps.setDate(2, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    canonical.append("HOLIDAY|").append(rs.getDate("holiday_date")).append('|')
                            .append(rs.getObject("holiday_id")).append('|')
                            .append(rs.getString("holiday_name")).append('|')
                            .append(rs.getTimestamp("updated_at").toInstant()).append('\n');
                }
            }
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new SQLException("Could not fingerprint the current schedule.", ex);
        }
    }

    private static Map<LocalDate, List<AssignmentRow>> groupByDay(List<AssignmentRow> rows) {
        Map<LocalDate, List<AssignmentRow>> result = new HashMap<>();
        for (AssignmentRow row : rows) result.computeIfAbsent(row.workDate(), ignored -> new ArrayList<>()).add(row);
        return result;
    }

    private static java.util.Optional<Shift> matchShift(AssignmentRow row, List<Shift> shifts) {
        if (row.shiftId() != null) {
            java.util.Optional<Shift> exact = shifts.stream().filter(shift -> shift.shiftId().equals(row.shiftId())).findFirst();
            if (exact.isPresent()) return exact;
        }
        if (row.shiftStart() == null || row.shiftEnd() == null) return java.util.Optional.empty();
        return shifts.stream().filter(shift -> shift.startTime().equals(row.shiftStart())
                && shift.endTime().equals(row.shiftEnd())).findFirst();
    }

    private static boolean isAvailable(int userId, LocalDate date,
                                       Map<AssignmentKey, AssignmentRow> anyStoreWeek,
                                       Set<AssignmentKey> proposedKeys) {
        AssignmentKey key = new AssignmentKey(userId, date);
        return !anyStoreWeek.containsKey(key) && !proposedKeys.contains(key);
    }

    private static int dailyCount(LocalDate date, Map<LocalDate, List<AssignmentRow>> existingByDay,
                                  Map<LocalDate, List<ScheduleEntry>> proposedByDay) {
        return existingByDay.getOrDefault(date, List.of()).size()
                + proposedByDay.getOrDefault(date, List.of()).size();
    }

    private static boolean lunchFitsShift(ScheduleEntry entry, LocalTime start, int durationMinutes) {
        return !start.isBefore(entry.shiftStartTime())
                && !start.plusMinutes(durationMinutes).isAfter(entry.shiftEndTime());
    }

    private static int minutes(LocalTime time) {
        return time.getHour() * 60 + time.getMinute();
    }


    private static LocalTime toTime(ResultSet rs, String column) throws SQLException {
        java.sql.Time value = rs.getTime(column);
        return value == null ? null : value.toLocalTime();
    }

    private static LocalDate currentDateForLocation(Connection conn, int locationId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(NULLIF(timezone, ''), 'America/New_York') FROM locations WHERE location_id = ?")) {
            ps.setInt(1, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new SQLException("The selected store no longer exists.");
                try {
                    return LocalDate.now(ZoneId.of(rs.getString(1)));
                } catch (Exception ignored) {
                    return LocalDate.now(ZoneId.of("America/New_York"));
                }
            }
        }
    }

    private static void requireLocationEditAccess(int locationId) throws SQLException {
        if (!PermissionManager.hasPermission("EDIT_EMPLOYEE_SCHEDULE")) {
            throw new SQLException("You do not have permission to edit employee schedules.");
        }
        Integer current = SessionManager.getCurrentLocationId();
        if (current == null) throw new SQLException("Select a store before scheduling employees.");
        if (current != locationId && !PermissionManager.hasPermission("SCHEDULE_OTHER_STORES")) {
            throw new SQLException("You do not have permission to schedule employees at another store.");
        }
    }

    private static void setCurrentUser(PreparedStatement ps, int idIndex, int nameIndex) throws SQLException {
        if (SessionManager.getCurrentUserId() == null) ps.setNull(idIndex, Types.INTEGER);
        else ps.setInt(idIndex, SessionManager.getCurrentUserId());
        ps.setString(nameIndex, SessionManager.getCurrentUserDisplayName());
    }

    private static <T> void shuffleEqual(List<T> values, RandomGenerator random) {
        for (int index = values.size() - 1; index > 0; index--) {
            int target = random.nextInt(index + 1);
            T value = values.get(index);
            values.set(index, values.get(target));
            values.set(target, value);
        }
    }
    private static final class PermissionManager{private static boolean hasPermission(String k){return request().permissions().contains(k.toUpperCase(java.util.Locale.ROOT));}}
    private static final class SessionManager{private static Integer getCurrentUserId(){return request().userId();}private static Integer getCurrentLocationId(){return request().locationId();}private static String getCurrentUserDisplayName(){return request().displayName();}}
    private record RequestContext(int userId,int locationId,String displayName,Set<String>permissions){}
}
