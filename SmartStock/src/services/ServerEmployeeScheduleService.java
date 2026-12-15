package services;

import data.DB;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;

public final class ServerEmployeeScheduleService {
    public static final int LUNCH_DURATION_MINUTES = EmployeeScheduleService.LUNCH_DURATION_MINUTES;
    private static final ThreadLocal<RequestContext> REQUEST_CONTEXT = new ThreadLocal<>();
    private static final Object SCHEMA_LOCK = new Object();
    private static volatile boolean schemaReady;

    public record StoreLocation(int locationId, String name, String timezone) {
        @Override
        public String toString() {
            return name;
        }
    }

    public record Employee(int userId, String displayName, String username, boolean administrator) {
        @Override
        public String toString() {
            return displayName;
        }
    }

    public record Shift(UUID shiftId, int locationId, String name, LocalTime startTime,
                        LocalTime endTime, boolean active, int displayOrder) {
        @Override
        public String toString() {
            return name;
        }
    }

    public record Holiday(UUID holidayId, LocalDate holidayDate, String name) {
    }

    public record Assignment(int userId, String displayName, String username, LocalDate workDate,
                             LocalTime lunchStartTime, UUID shiftId, String shiftName,
                             LocalTime shiftStartTime, LocalTime shiftEndTime, int lunchDurationMinutes,
                             LocalTime dayFirstLunch, Integer dayMinimumWorking, String workingAtStore) {
        public LocalTime lunchEndTime() {
            return lunchStartTime == null ? null : lunchStartTime.plusMinutes(lunchDurationMinutes);
        }
    }

    private ServerEmployeeScheduleService() {
    }

    public static void bindRequest(int userId, int locationId, String displayName,
                                   Set<String> permissions) {
        REQUEST_CONTEXT.set(new RequestContext(userId, locationId, displayName,
                permissions == null ? Set.of() : Set.copyOf(permissions)));
    }
    public static void clearRequest() { REQUEST_CONTEXT.remove(); }
    private static RequestContext request() { RequestContext c=REQUEST_CONTEXT.get();if(c==null)throw new IllegalStateException("Server schedule request context is missing.");return c; }

    public static void ensureSchema(Connection conn) throws SQLException {
        if (schemaReady) return;
        synchronized (SCHEMA_LOCK) {
            if (schemaReady) return;
            ensureSchemaInternal(conn);
            schemaReady = true;
        }
    }

    private static void ensureSchemaInternal(Connection conn) throws SQLException {
        SchemaContractService.requireLocalReady(conn);
    }

    public static List<StoreLocation> loadAccessibleLocations() throws SQLException {
        requirePermission("VIEW_EMPLOYEE_SCHEDULE", "view employee schedules");
        Integer currentLocationId = SessionManager.getCurrentLocationId();
        if (currentLocationId == null) {
            throw new SQLException("Select a store before opening the employee schedule.");
        }
        boolean allStores = PermissionManager.hasPermission("SCHEDULE_OTHER_STORES");
        String sql = allStores
                ? "SELECT location_id, name, COALESCE(NULLIF(timezone, ''), 'America/New_York') AS timezone FROM locations ORDER BY LOWER(name), location_id"
                : "SELECT location_id, name, COALESCE(NULLIF(timezone, ''), 'America/New_York') AS timezone FROM locations WHERE location_id = ?";
        List<StoreLocation> locations = new ArrayList<>();
        try (Connection conn = DB.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ensureSchema(conn);
            if (!allStores) {
                ps.setInt(1, currentLocationId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    locations.add(new StoreLocation(rs.getInt("location_id"), rs.getString("name"), rs.getString("timezone")));
                }
            }
        }
        if (locations.isEmpty()) {
            throw new SQLException("The selected store no longer exists.");
        }
        return locations;
    }

    public static List<Employee> loadActiveEmployees(int locationId) throws SQLException {
        requireLocationAccess(locationId, false);
        String sql = """
                SELECT u.user_id,
                       COALESCE(NULLIF(TRIM(u.full_name), ''),
                                NULLIF(TRIM(CONCAT_WS(' ', u.first_name, u.last_name)), ''),
                                u.username) AS display_name,
                       u.username,
                       r.role_name
                FROM users u
                LEFT JOIN roles r ON r.role_id = u.role_id
                WHERE COALESCE(u.is_active, TRUE) = TRUE
                  AND (
                      EXISTS (SELECT 1 FROM user_locations ul WHERE ul.user_id = u.user_id AND ul.location_id = ?)
                      OR NOT EXISTS (SELECT 1 FROM user_locations any_ul WHERE any_ul.user_id = u.user_id)
                  )
                ORDER BY LOWER(COALESCE(NULLIF(TRIM(u.full_name), ''),
                                        NULLIF(TRIM(CONCAT_WS(' ', u.first_name, u.last_name)), ''),
                                        u.username)), u.user_id
                """;
        List<Employee> employees = new ArrayList<>();
        try (Connection conn = DB.getConnection()) {
            ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, locationId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        employees.add(new Employee(rs.getInt("user_id"), rs.getString("display_name"), rs.getString("username"),
                                isAdministratorRole(rs.getString("role_name"))));
                    }
                }
            }
        }
        return employees;
    }

    static boolean isAdministratorRole(String roleName) {
        if (roleName == null) return false;
        return Set.of("ADMIN", "ADMINISTRATOR", "OWNER").contains(roleName.trim().toUpperCase(java.util.Locale.ROOT));
    }

    public static List<Shift> loadShifts(int locationId, boolean includeInactive) throws SQLException {
        requireLocationAccess(locationId, false);
        String sql = """
                SELECT shift_id, location_id, shift_name, start_time, end_time, is_active, display_order
                FROM employee_schedule_shifts
                WHERE location_id = ? AND (? OR is_active)
                ORDER BY is_active DESC, display_order, start_time, LOWER(shift_name)
                """;
        List<Shift> shifts = new ArrayList<>();
        try (Connection conn = DB.getConnection()) {
            ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, locationId);
                ps.setBoolean(2, includeInactive);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        shifts.add(readShift(rs));
                    }
                }
            }
        }
        return shifts;
    }

    public static Map<LocalDate, List<Assignment>> loadWeek(int locationId, LocalDate weekStart) throws SQLException {
        return loadRange(locationId, weekStart, weekStart.plusDays(6));
    }

    public static Map<LocalDate, List<Assignment>> loadRange(int locationId, LocalDate periodStart,
                                                            LocalDate periodEnd) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return loadRange(conn, locationId, periodStart, periodEnd);
        }
    }

    static Map<LocalDate, List<Assignment>> loadRange(Connection conn, int locationId, LocalDate periodStart,
                                                       LocalDate periodEnd) throws SQLException {
        requireLocationAccess(locationId, false);
        if (periodStart == null || periodEnd == null || periodEnd.isBefore(periodStart)) {
            throw new SQLException("A valid schedule date range is required.");
        }
        String sql = """
                SELECT s.user_id, s.work_date, s.lunch_start_time, s.lunch_duration_minutes, s.shift_id,
                       s.shift_name_snapshot, s.shift_start_time, s.shift_end_time,
                       CASE WHEN s.location_id = ? THEN s.day_first_lunch END AS day_first_lunch,
                       CASE WHEN s.location_id = ? THEN s.day_minimum_working END AS day_minimum_working,
                       COALESCE(NULLIF(TRIM(u.full_name), ''),
                                NULLIF(TRIM(CONCAT_WS(' ', u.first_name, u.last_name)), ''),
                                u.username) AS display_name,
                       u.username,
                       CASE WHEN s.location_id <> ? THEN work_store.name END AS working_at_store
                FROM employee_schedule_assignments s
                JOIN users u ON u.user_id = s.user_id
                JOIN locations work_store ON work_store.location_id = s.location_id
                WHERE (s.location_id = ? OR s.origin_location_id = ?) AND s.work_date BETWEEN ? AND ?
                ORDER BY s.work_date, s.shift_start_time NULLS LAST,
                         LOWER(COALESCE(NULLIF(TRIM(u.full_name), ''),
                                        NULLIF(TRIM(CONCAT_WS(' ', u.first_name, u.last_name)), ''), u.username))
                """;
        Map<LocalDate, List<Assignment>> assignments = new LinkedHashMap<>();
        for (LocalDate date = periodStart; !date.isAfter(periodEnd); date = date.plusDays(1)) {
            assignments.put(date, new ArrayList<>());
        }
        ensureSchema(conn);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int parameter = 1; parameter <= 5; parameter++) {
                ps.setInt(parameter, locationId);
            }
            ps.setDate(6, Date.valueOf(periodStart));
            ps.setDate(7, Date.valueOf(periodEnd));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate date = rs.getDate("work_date").toLocalDate();
                    assignments.get(date).add(new Assignment(
                            rs.getInt("user_id"), rs.getString("display_name"), rs.getString("username"), date,
                            toLocalTime(rs, "lunch_start_time"),
                            rs.getObject("shift_id", UUID.class), rs.getString("shift_name_snapshot"),
                            toLocalTime(rs, "shift_start_time"), toLocalTime(rs, "shift_end_time"), rs.getInt("lunch_duration_minutes"),
                            toLocalTime(rs, "day_first_lunch"), rs.getObject("day_minimum_working", Integer.class),
                            rs.getString("working_at_store")
                    ));
                }
            }
        }
        return assignments;
    }

    public static Map<LocalDate, Holiday> loadHolidays(LocalDate periodStart,
                                                       LocalDate periodEnd) throws SQLException {
        requirePermission("VIEW_EMPLOYEE_SCHEDULE", "view employee schedules");
        if (periodStart == null || periodEnd == null || periodEnd.isBefore(periodStart)) {
            throw new SQLException("A valid holiday date range is required.");
        }
        Map<LocalDate, Holiday> holidays = new LinkedHashMap<>();
        try (Connection conn = DB.getConnection()) {
            ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT holiday_id, holiday_date, holiday_name
                    FROM employee_schedule_holidays
                    WHERE holiday_date BETWEEN ? AND ?
                    ORDER BY holiday_date
                    """)) {
                ps.setDate(1, Date.valueOf(periodStart));
                ps.setDate(2, Date.valueOf(periodEnd));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate date = rs.getDate("holiday_date").toLocalDate();
                        holidays.put(date, new Holiday(rs.getObject("holiday_id", UUID.class),
                                date, rs.getString("holiday_name")));
                    }
                }
            }
        }
        return holidays;
    }

    public static Map<LocalDate, Holiday> loadCurrentStoreHolidaysForTimeClock(LocalDate periodStart,
                                                                                LocalDate periodEnd) throws SQLException {
        requirePermission("TIME_CLOCK", "view store holidays on the time clock");
        return loadHolidaysDirect(periodStart, periodEnd);
    }

    private static Map<LocalDate, Holiday> loadHolidaysDirect(LocalDate periodStart,
                                                              LocalDate periodEnd) throws SQLException {
        if (periodStart == null || periodEnd == null || periodEnd.isBefore(periodStart)) {
            throw new SQLException("A valid holiday date range is required.");
        }
        Map<LocalDate, Holiday> holidays = new LinkedHashMap<>();
        try (Connection conn = DB.getConnection()) {
            ensureSchema(conn);
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT holiday_id, holiday_date, holiday_name
                    FROM employee_schedule_holidays
                    WHERE holiday_date BETWEEN ? AND ?
                    ORDER BY holiday_date
                    """)) {
                ps.setDate(1, Date.valueOf(periodStart));
                ps.setDate(2, Date.valueOf(periodEnd));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate date = rs.getDate("holiday_date").toLocalDate();
                        holidays.put(date, new Holiday(rs.getObject("holiday_id", UUID.class),
                                date, rs.getString("holiday_name")));
                    }
                }
            }
        }
        return holidays;
    }

    public static void saveHoliday(LocalDate holidayDate, String holidayName) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            saveHoliday(conn, holidayDate, holidayName);
        }
    }

    public static void saveHoliday(Connection conn, LocalDate holidayDate, String holidayName) throws SQLException {
        requirePermission("EDIT_EMPLOYEE_SCHEDULE", "edit employee schedules");
        if (holidayDate == null) throw new SQLException("Select a holiday date.");
        String cleanName = holidayName == null ? "" : holidayName.trim();
        if (cleanName.isBlank()) cleanName = "Holiday";
        ensureSchema(conn);
        try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO employee_schedule_holidays (
                        holiday_id, holiday_date, holiday_name,
                        created_by_user_id, created_by_name, updated_by_user_id, updated_by_name
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (holiday_date)
                    DO UPDATE SET holiday_name = EXCLUDED.holiday_name,
                                  updated_by_user_id = EXCLUDED.updated_by_user_id,
                                  updated_by_name = EXCLUDED.updated_by_name,
                                  updated_at = CURRENT_TIMESTAMP
                    """)) {
                ps.setObject(1, UUID.nameUUIDFromBytes(
                        ("employee-schedule-holiday:" + holidayDate).getBytes(StandardCharsets.UTF_8)));
                ps.setDate(2, Date.valueOf(holidayDate));
                ps.setString(3, cleanName);
                setCurrentUser(ps, 4, 5);
                setCurrentUser(ps, 6, 7);
            ps.executeUpdate();
        }
    }

    public static void removeHoliday(LocalDate holidayDate) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            removeHoliday(conn, holidayDate);
        }
    }

    public static void removeHoliday(Connection conn, LocalDate holidayDate) throws SQLException {
        requirePermission("EDIT_EMPLOYEE_SCHEDULE", "edit employee schedules");
        ensureSchema(conn);
        ReferenceDataSyncService.recordTombstone(conn, "employee_schedule_holidays", Map.of(
                "holiday_date", holidayDate.toString()
        ));
        try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM employee_schedule_holidays
                    WHERE holiday_date = ?
                    """)) {
            ps.setDate(1, Date.valueOf(holidayDate));
            ps.executeUpdate();
        }
    }

    public static void addEmployees(int locationId, LocalDate workDate, List<Employee> employees,
                                    UUID shiftId, LocalTime lunchStartTime) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            addEmployees(conn, locationId, workDate, employees, shiftId, lunchStartTime);
        }
    }

    public static void addEmployees(Connection conn, int locationId, LocalDate workDate, List<Employee> employees,
                                    UUID shiftId, LocalTime lunchStartTime) throws SQLException {
        addEmployees(conn, locationId, workDate, employees, shiftId, lunchStartTime, null);
    }

    public static void addEmployees(Connection conn, int locationId, LocalDate workDate, List<Employee> employees,
                                    UUID shiftId, LocalTime lunchStartTime, Integer lunchDurationMinutes) throws SQLException {
        requireLocationAccess(locationId, true);
        validateLunchDuration(lunchDurationMinutes);
        if (employees == null || employees.isEmpty()) {
            return;
        }
        if (lunchStartTime == null) {
            throw new SQLException("A lunch start time is required for scheduled employees.");
        }
        ensureSchema(conn);
        Shift shift = requireShift(conn, locationId, shiftId, true);
        try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO employee_schedule_assignments (
                        location_id, user_id, work_date, lunch_start_time, shift_id,
                        shift_name_snapshot, shift_start_time, shift_end_time,
                        created_by_user_id, created_by_name, lunch_duration_minutes
                    )
                    SELECT ?, u.user_id, ?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, 45)
                    FROM users u
                    WHERE u.user_id = ? AND COALESCE(u.is_active, TRUE) = TRUE
                      AND (EXISTS (SELECT 1 FROM user_locations ul WHERE ul.user_id = u.user_id AND ul.location_id = ?)
                           OR NOT EXISTS (SELECT 1 FROM user_locations any_ul WHERE any_ul.user_id = u.user_id))
                      AND NOT EXISTS (SELECT 1 FROM employee_schedule_assignments a WHERE a.user_id = u.user_id
                          AND a.work_date = ? AND a.location_id <> ? AND a.origin_location_id IS NOT NULL)
                    ON CONFLICT (location_id, user_id, work_date)
                    DO UPDATE SET lunch_start_time = EXCLUDED.lunch_start_time,
                                  lunch_duration_minutes = COALESCE(?, employee_schedule_assignments.lunch_duration_minutes),
                                  shift_id = EXCLUDED.shift_id,
                                  shift_name_snapshot = EXCLUDED.shift_name_snapshot,
                                  shift_start_time = EXCLUDED.shift_start_time,
                                  shift_end_time = EXCLUDED.shift_end_time,
                                  created_by_user_id = EXCLUDED.created_by_user_id,
                                  created_by_name = EXCLUDED.created_by_name,
                                  updated_at = CURRENT_TIMESTAMP
                    """)) {
                for (Employee employee : employees) {
                    ps.setInt(1, locationId);
                    ps.setDate(2, Date.valueOf(workDate));
                    ps.setTime(3, java.sql.Time.valueOf(lunchStartTime));
                    ps.setObject(4, shift.shiftId());
                    ps.setString(5, shift.name());
                    ps.setTime(6, java.sql.Time.valueOf(shift.startTime()));
                    ps.setTime(7, java.sql.Time.valueOf(shift.endTime()));
                    setCurrentUser(ps, 8, 9);
                    ps.setObject(10, lunchDurationMinutes, java.sql.Types.INTEGER);
                    ps.setInt(11, employee.userId());
                    ps.setInt(12, locationId);
                    ps.setObject(13, workDate);
                    ps.setInt(14, locationId);
                    ps.setObject(15, lunchDurationMinutes, java.sql.Types.INTEGER);
                    ps.addBatch();
                }
            ps.executeBatch();
        }
    }

    public static void updateAssignment(int locationId, int userId, LocalDate workDate,
                                        UUID shiftId, LocalTime lunchStartTime) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            updateAssignment(conn, locationId, userId, workDate, shiftId, lunchStartTime);
        }
    }

    public static void updateAssignment(Connection conn, int locationId, int userId, LocalDate workDate,
                                        UUID shiftId, LocalTime lunchStartTime) throws SQLException {
        updateAssignment(conn, locationId, userId, workDate, shiftId, lunchStartTime, null);
    }

    public static void updateAssignment(Connection conn, int locationId, int userId, LocalDate workDate,
                                        UUID shiftId, LocalTime lunchStartTime, Integer lunchDurationMinutes) throws SQLException {
        requireLocationAccess(locationId, true);
        validateLunchDuration(lunchDurationMinutes);
        if (lunchStartTime == null) {
            throw new SQLException("A lunch start time is required.");
        }
        ensureSchema(conn);
        Shift shift = requireShift(conn, locationId, shiftId, true);
        try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE employee_schedule_assignments
                    SET lunch_start_time = ?, shift_id = ?, shift_name_snapshot = ?,
                        shift_start_time = ?, shift_end_time = ?, lunch_duration_minutes = COALESCE(?, lunch_duration_minutes)
                    WHERE location_id = ? AND user_id = ? AND work_date = ?
                    """)) {
                ps.setTime(1, java.sql.Time.valueOf(lunchStartTime));
                ps.setObject(2, shift.shiftId());
                ps.setString(3, shift.name());
                ps.setTime(4, java.sql.Time.valueOf(shift.startTime()));
                ps.setTime(5, java.sql.Time.valueOf(shift.endTime()));
                ps.setObject(6, lunchDurationMinutes, java.sql.Types.INTEGER);
                ps.setInt(7, locationId);
                ps.setInt(8, userId);
                ps.setDate(9, Date.valueOf(workDate));
                if (ps.executeUpdate() == 0) {
                    throw new SQLException("This schedule assignment no longer exists.");
                }
        }
    }

    static void validateLunchDuration(Integer minutes) throws SQLException {
        if (minutes != null && minutes != LUNCH_DURATION_MINUTES && minutes != EmployeeScheduleService.SHORT_LUNCH_DURATION_MINUTES) {
            throw new SQLException("Lunch duration must be 30 or 45 minutes.", "22023");
        }
    }

    static Integer requestedLunchDuration(com.google.gson.JsonObject request) throws SQLException {
        var value = request.get("lunchDurationMinutes");
        if (value == null || value.isJsonNull()) return null;
        if (value.isJsonPrimitive()) {
            if ("30".equals(value.getAsString())) return EmployeeScheduleService.SHORT_LUNCH_DURATION_MINUTES;
            if ("45".equals(value.getAsString())) return LUNCH_DURATION_MINUTES;
        }
        throw new SQLException("Lunch duration must be 30 or 45 minutes.", "22023");
    }

    public static Shift saveShift(int locationId, UUID shiftId, String name, LocalTime startTime,
                                  LocalTime endTime, boolean active) throws SQLException {
        int order = 0;
        try (Connection conn = DB.getConnection(); PreparedStatement ps = conn.prepareStatement(
                shiftId == null
                        ? "SELECT COALESCE(MAX(display_order), -1) + 1 FROM employee_schedule_shifts WHERE location_id = ?"
                        : "SELECT display_order FROM employee_schedule_shifts WHERE location_id = ? AND shift_id = ?")) {
            ps.setInt(1, locationId);
            if (shiftId != null) ps.setObject(2, shiftId);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) order = rs.getInt(1); }
        }
        return saveShift(locationId, shiftId, name, startTime, endTime, active, order, true);
    }

    public static Shift saveShift(int locationId, UUID shiftId, String name, LocalTime startTime,
                                  LocalTime endTime, boolean active, int displayOrder,
                                  boolean propagateToCurrentAndFuture) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            conn.setAutoCommit(false);
            try {
                Shift result = saveShift(conn, locationId, shiftId, name, startTime, endTime, active,
                        displayOrder, propagateToCurrentAndFuture);
                conn.commit();
                return result;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public static Shift saveShift(Connection conn, int locationId, UUID shiftId, String name, LocalTime startTime,
                                  LocalTime endTime, boolean active, int displayOrder,
                                  boolean propagateToCurrentAndFuture) throws SQLException {
        requireLocationAccess(locationId, true);
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isBlank()) {
            throw new SQLException("Enter a shift name.");
        }
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new SQLException("Shift end time must be later than its start time.");
        }
        UUID savedId = shiftId == null ? UUID.randomUUID() : shiftId;
        ensureSchema(conn);
        try {
                if (shiftId == null) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO employee_schedule_shifts (
                                shift_id, location_id, shift_name, start_time, end_time,
                                is_active, display_order, created_by_user_id, created_by_name,
                                updated_by_user_id, updated_by_name
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)) {
                        ps.setObject(1, savedId);
                        ps.setInt(2, locationId);
                        ps.setString(3, cleanName);
                        ps.setTime(4, java.sql.Time.valueOf(startTime));
                        ps.setTime(5, java.sql.Time.valueOf(endTime));
                        ps.setBoolean(6, active);
                        ps.setInt(7, displayOrder);
                        setCurrentUser(ps, 8, 9);
                        setCurrentUser(ps, 10, 11);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE employee_schedule_shifts
                            SET shift_name = ?, start_time = ?, end_time = ?, is_active = ?, display_order = ?,
                                updated_by_user_id = ?, updated_by_name = ?
                            WHERE location_id = ? AND shift_id = ?
                            """)) {
                        ps.setString(1, cleanName);
                        ps.setTime(2, java.sql.Time.valueOf(startTime));
                        ps.setTime(3, java.sql.Time.valueOf(endTime));
                        ps.setBoolean(4, active);
                        ps.setInt(5, displayOrder);
                        setCurrentUser(ps, 6, 7);
                        ps.setInt(8, locationId);
                        ps.setObject(9, savedId);
                        if (ps.executeUpdate() == 0) {
                            throw new SQLException("This shift no longer exists.");
                        }
                    }
                }
                if (shiftId != null && propagateToCurrentAndFuture) {
                    LocalDate today = currentDateForLocation(conn, locationId);
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE employee_schedule_assignments
                            SET shift_name_snapshot = ?, shift_start_time = ?, shift_end_time = ?
                            WHERE location_id = ? AND shift_id = ? AND work_date >= ?
                            """)) {
                        ps.setString(1, cleanName);
                        ps.setTime(2, java.sql.Time.valueOf(startTime));
                        ps.setTime(3, java.sql.Time.valueOf(endTime));
                        ps.setInt(4, locationId);
                        ps.setObject(5, savedId);
                        ps.setDate(6, Date.valueOf(today));
                        ps.executeUpdate();
                    }
                }
            return new Shift(savedId, locationId, cleanName, startTime, endTime, active, displayOrder);
        } catch (SQLException ex) {
            if ("23505".equals(ex.getSQLState())) {
                throw new SQLException("A shift with that name already exists for this store.", ex);
            }
            throw ex;
        }
    }

    public static void updateShiftOrder(int locationId, List<UUID> shiftIds) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            updateShiftOrder(conn, locationId, shiftIds);
        }
    }

    public static void updateShiftOrder(Connection conn, int locationId, List<UUID> shiftIds) throws SQLException {
        requireLocationAccess(locationId, true);
        if (shiftIds == null || shiftIds.isEmpty()) {
            return;
        }
        ensureSchema(conn);
        try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE employee_schedule_shifts
                    SET display_order = ?, updated_by_user_id = ?, updated_by_name = ?
                    WHERE location_id = ? AND shift_id = ?
                    """)) {
                int order = 10;
                for (UUID shiftId : shiftIds) {
                    ps.setInt(1, order);
                    setCurrentUser(ps, 2, 3);
                    ps.setInt(4, locationId);
                    ps.setObject(5, shiftId);
                    ps.addBatch();
                    order += 10;
                }
            ps.executeBatch();
        }
    }

    public static void removeEmployee(int locationId, int userId, LocalDate workDate) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            conn.setAutoCommit(false);
            try {
                removeEmployee(conn, locationId, userId, workDate);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public static void removeEmployee(Connection conn, int locationId, int userId, LocalDate workDate) throws SQLException {
        requireLocationAccess(locationId, true);
        ensureSchema(conn);
        SchedulerWebRevision.lockForWrite(conn);
        ServerEmployeeAutoScheduleService.replanLunchesAfterRemoval(conn, locationId, userId, workDate);
        ReferenceDataSyncService.recordTombstone(conn, "employee_schedule_assignments", Map.of(
                    "location_id", locationId,
                    "user_id", userId,
                    "work_date", workDate.toString()
            ));
        try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM employee_schedule_assignments
                    WHERE location_id = ? AND user_id = ? AND work_date = ?
                    """)) {
                ps.setInt(1, locationId);
                ps.setInt(2, userId);
                ps.setDate(3, Date.valueOf(workDate));
            ps.executeUpdate();
        }
    }

    static final class StoreAssignmentConflict extends SQLException {
        StoreAssignmentConflict(String message) {
            super(message);
        }
    }

    static void assignToStore(Connection conn, int locationId, int destinationId, int userId, LocalDate date)
            throws SQLException {
        requireLocationAccess(locationId, true);
        requireLocationAccess(destinationId, true);
        requirePermission("SCHEDULE_OTHER_STORES", "schedule employees at another store");
        if (locationId == destinationId) throw new StoreAssignmentConflict("Choose a different store.");
        ensureSchema(conn);
        SchedulerWebRevision.lockForWrite(conn);
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM locations WHERE location_id = ?")) {
            ps.setInt(1, destinationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new StoreAssignmentConflict("The selected store no longer exists.");
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT 1 FROM employee_schedule_assignments
                WHERE user_id = ? AND work_date = ? AND location_id <> ?
                """)) {
            ps.setInt(1, userId);
            ps.setObject(2, date);
            ps.setInt(3, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) throw new StoreAssignmentConflict("This employee already has a shift at another store that day.");
            }
        }
        try {
            ServerEmployeeAutoScheduleService.replanLunchesAfterRemoval(conn, locationId, userId, date);
        } catch (ServerEmployeeAutoScheduleService.LunchReplanConflict e) {
            throw new ServerEmployeeAutoScheduleService.LunchReplanConflict("The current store", e);
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE employee_schedule_assignments a
                SET location_id = ?,
                    origin_location_id = NULLIF(COALESCE(a.origin_location_id, a.location_id), ?),
                    shift_id = (SELECT s.shift_id FROM employee_schedule_shifts s
                                WHERE s.location_id = ? AND s.is_active
                                  AND s.start_time = a.shift_start_time AND s.end_time = a.shift_end_time
                                ORDER BY (s.shift_name = a.shift_name_snapshot) DESC NULLS LAST,
                                         s.display_order, s.shift_id LIMIT 1),
                    day_first_lunch = NULL, day_minimum_working = NULL, lunch_start_time = NULL
                WHERE a.location_id = ? AND a.user_id = ? AND a.work_date = ?
                """)) {
            ps.setInt(1, destinationId);
            ps.setInt(2, destinationId);
            ps.setInt(3, destinationId);
            ps.setInt(4, locationId);
            ps.setInt(5, userId);
            ps.setObject(6, date);
            if (ps.executeUpdate() != 1) throw new StoreAssignmentConflict("This schedule assignment no longer exists.");
        }
        ReferenceDataSyncService.recordTombstone(conn, "employee_schedule_assignments", Map.of(
                "location_id", locationId, "user_id", userId, "work_date", date.toString()));
        try {
            ServerEmployeeAutoScheduleService.replanDayLunches(conn, destinationId, date, null);
        } catch (ServerEmployeeAutoScheduleService.LunchReplanConflict e) {
            throw new ServerEmployeeAutoScheduleService.LunchReplanConflict("The destination store", e);
        }
    }

    public static int clearSchedule(int locationId, LocalDate periodStart, LocalDate periodEnd) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int result = clearSchedule(conn, locationId, periodStart, periodEnd);
                conn.commit();
                return result;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public static int clearSchedule(Connection conn, int locationId, LocalDate periodStart, LocalDate periodEnd) throws SQLException {
        requireLocationAccess(locationId, true);
        if (periodStart == null || periodEnd == null || periodEnd.isBefore(periodStart)) {
            throw new SQLException("Select a valid schedule period to clear.");
        }
        ensureSchema(conn);
        try {
                List<Map<String, Object>> assignmentKeys = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT user_id, work_date
                        FROM employee_schedule_assignments
                        WHERE location_id = ? AND work_date BETWEEN ? AND ?
                        FOR UPDATE
                        """)) {
                    ps.setInt(1, locationId);
                    ps.setDate(2, Date.valueOf(periodStart));
                    ps.setDate(3, Date.valueOf(periodEnd));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            assignmentKeys.add(Map.of(
                                    "location_id", locationId,
                                    "user_id", rs.getInt("user_id"),
                                    "work_date", rs.getDate("work_date").toLocalDate().toString()
                            ));
                        }
                    }
                }
                for (Map<String, Object> key : assignmentKeys) {
                    ReferenceDataSyncService.recordTombstone(conn, "employee_schedule_assignments", key);
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        DELETE FROM employee_schedule_assignments
                        WHERE location_id = ? AND work_date BETWEEN ? AND ?
                        """)) {
                    ps.setInt(1, locationId);
                    ps.setDate(2, Date.valueOf(periodStart));
                    ps.setDate(3, Date.valueOf(periodEnd));
                return ps.executeUpdate();
                }
        } catch (SQLException ex) {
            throw ex;
        }
    }

    private static void requireLocationAccess(int locationId, boolean edit) throws SQLException {
        requirePermission(edit ? "EDIT_EMPLOYEE_SCHEDULE" : "VIEW_EMPLOYEE_SCHEDULE",
                edit ? "edit employee schedules" : "view employee schedules");
        Integer current = SessionManager.getCurrentLocationId();
        if (current == null) {
            throw new SQLException("Select a store before opening the employee schedule.");
        }
        if (current != locationId && !PermissionManager.hasPermission("SCHEDULE_OTHER_STORES")) {
            throw new SQLException("You do not have permission to schedule employees at another store.");
        }
    }

    private static void requirePermission(String permission, String action) throws SQLException {
        if (!PermissionManager.hasPermission(permission)) {
            throw new SQLException("You do not have permission to " + action + ".");
        }
    }

    private static Shift requireShift(Connection conn, int locationId, UUID shiftId, boolean activeOnly) throws SQLException {
        if (shiftId == null) {
            throw new SQLException("Select a shift.");
        }
        String sql = """
                SELECT shift_id, location_id, shift_name, start_time, end_time, is_active, display_order
                FROM employee_schedule_shifts
                WHERE location_id = ? AND shift_id = ? AND (? = FALSE OR is_active)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, locationId);
            ps.setObject(2, shiftId);
            ps.setBoolean(3, activeOnly);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return readShift(rs);
                }
            }
        }
        throw new SQLException("The selected shift is unavailable for this store.");
    }

    private static Shift readShift(ResultSet rs) throws SQLException {
        return new Shift(rs.getObject("shift_id", UUID.class), rs.getInt("location_id"),
                rs.getString("shift_name"), rs.getTime("start_time").toLocalTime(),
                rs.getTime("end_time").toLocalTime(), rs.getBoolean("is_active"), rs.getInt("display_order"));
    }

    private static LocalDate currentDateForLocation(Connection conn, int locationId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COALESCE(NULLIF(timezone, ''), 'America/New_York') FROM locations WHERE location_id = ?")) {
            ps.setInt(1, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("The selected store no longer exists.");
                }
                try {
                    return LocalDate.now(ZoneId.of(rs.getString(1)));
                } catch (Exception ignored) {
                    return LocalDate.now(ZoneId.of("America/New_York"));
                }
            }
        }
    }

    private static LocalTime toLocalTime(ResultSet rs, String column) throws SQLException {
        java.sql.Time value = rs.getTime(column);
        return value == null ? null : value.toLocalTime();
    }

    private static void setCurrentUser(PreparedStatement ps, int idIndex, int nameIndex) throws SQLException {
        if (SessionManager.getCurrentUserId() == null) {
            ps.setNull(idIndex, Types.INTEGER);
        } else {
            ps.setInt(idIndex, SessionManager.getCurrentUserId());
        }
        ps.setString(nameIndex, SessionManager.getCurrentUserDisplayName());
    }

    private static final class PermissionManager { private static boolean hasPermission(String k){return request().permissions().contains(k.toUpperCase(java.util.Locale.ROOT));} }
    private static final class SessionManager { private static Integer getCurrentUserId(){return request().userId();}private static Integer getCurrentLocationId(){return request().locationId();}private static String getCurrentUserDisplayName(){return request().displayName();} }
    private record RequestContext(int userId,int locationId,String displayName,Set<String>permissions){}
}
