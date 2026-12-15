package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "smartstock.test.scheduleStoreJdbc",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:55451/postgres")
class ScheduleStoreAssignmentDatabaseTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 9);
    private static final Set<String> EDIT = Set.of("EDIT_EMPLOYEE_SCHEDULE");
    private static final Set<String> CROSS_STORE = Set.of("VIEW_EMPLOYEE_SCHEDULE", "EDIT_EMPLOYEE_SCHEDULE", "SCHEDULE_OTHER_STORES");

    @Test
    void movesOneShiftAndReplansBothStoresAtomically() throws Exception {
        try (Connection conn = DriverManager.getConnection(System.getProperty("smartstock.test.scheduleStoreJdbc"),
                "schedule_store_test", "")) {
            try (var sql = conn.createStatement(); var row = sql.executeQuery("SELECT to_regclass('public.locations')")) {
                assertTrue(row.next());
                assertNull(row.getString(1), "Use a fresh disposable test cluster");
            }
            SchemaContractService.installLocalBaseline(conn);
            try (var sql = conn.createStatement()) {
                sql.execute("""
                        INSERT INTO locations(location_id,name,timezone,receipt_store_code) VALUES
                            (901,'Skeldon','America/Guyana','0901'),(902,'Rosehall','America/Guyana','0902');
                        INSERT INTO users(user_id,username,full_name,role_id,is_active) VALUES
                            (901,'store-move','Moved Employee',1,true),(902,'stay-one','First Employee',1,true),
                            (903,'stay-two','Second Employee',1,true),(904,'destination','Rosehall Employee',1,true);
                        INSERT INTO user_locations(user_id,location_id) VALUES (901,901);
                        INSERT INTO employee_schedule_shifts(shift_id,location_id,shift_name,start_time,end_time) VALUES
                            ('00000000-0000-0000-0000-000000000901',901,'Day','08:00','17:00'),
                            ('00000000-0000-0000-0000-000000000902',902,'Day','08:00','17:00');
                        INSERT INTO employee_schedule_assignments(location_id,user_id,work_date,shift_id,shift_name_snapshot,
                            shift_start_time,shift_end_time,lunch_start_time,day_first_lunch,day_minimum_working)
                        SELECT s.location_id,v.user_id,DATE '2026-12-09',s.shift_id,s.shift_name,
                               s.start_time,s.end_time,v.lunch,v.first_lunch,v.minimum
                        FROM (VALUES (901,901,TIME '11:30',TIME '11:30',1),(901,902,TIME '12:15',TIME '11:30',1),
                                     (901,903,TIME '13:00',TIME '11:30',1),(902,904,TIME '12:45',TIME '12:00',2))
                             AS v(location_id,user_id,lunch,first_lunch,minimum)
                        JOIN employee_schedule_shifts s USING (location_id)
                        """);
            }
            SchemaContractService.requireLocalReady(conn);
            conn.setAutoCommit(false);
            try {
                ServerEmployeeScheduleService.bindRequest(901, 901, "Scheduler", EDIT);
                assertThrows(SQLException.class, () -> ServerEmployeeScheduleService.assignToStore(conn, 901, 902, 901, DATE));
                ServerEmployeeScheduleService.bindRequest(901, 901, "Scheduler", CROSS_STORE);
                var conflict = assertThrows(ServerEmployeeAutoScheduleService.LunchReplanConflict.class,
                        () -> ServerEmployeeScheduleService.assignToStore(conn, 901, 902, 901, DATE));
                assertTrue(conflict.getMessage().contains("destination store"));
                conn.rollback();
                assertEquals(3, countAssignments(conn, 901));
                assertEquals(1, countAssignments(conn, 902));
                try (var sql = conn.createStatement()) {
                    sql.executeUpdate("UPDATE employee_schedule_assignments SET day_minimum_working=1 WHERE location_id=902");
                }
                ServerEmployeeScheduleService.assignToStore(conn, 901, 902, 901, DATE);
                assertEquals(2, countAssignments(conn, 901));
                assertEquals(2, countAssignments(conn, 902));
                var origin = ServerEmployeeScheduleService.loadRange(conn, 901, DATE, DATE).get(DATE);
                var destination = ServerEmployeeScheduleService.loadRange(conn, 902, DATE, DATE).get(DATE);
                assertEquals("Rosehall", origin.stream().filter(row -> row.userId() == 901).findFirst().orElseThrow().workingAtStore());
                assertNull(destination.stream().filter(row -> row.userId() == 901).findFirst().orElseThrow().workingAtStore());
                try (var sql = conn.createStatement(); var row = sql.executeQuery("""
                        SELECT location_id,origin_location_id,shift_id,lunch_start_time,day_first_lunch
                        FROM employee_schedule_assignments WHERE user_id=901
                        """)) {
                    assertTrue(row.next());
                    assertEquals(902, row.getInt("location_id"));
                    assertEquals(901, row.getInt("origin_location_id"));
                    assertEquals("00000000-0000-0000-0000-000000000902", row.getString("shift_id"));
                    assertEquals(LocalTime.of(12, 45), row.getObject("lunch_start_time", LocalTime.class));
                    assertEquals(LocalTime.NOON, row.getObject("day_first_lunch", LocalTime.class));
                    assertFalse(row.next());
                }
                try (var sql = conn.createStatement(); var row = sql.executeQuery("""
                        SELECT MIN(lunch_start_time) FROM employee_schedule_assignments WHERE location_id=901
                        """)) {
                    assertTrue(row.next());
                    assertEquals(LocalTime.of(11, 30), row.getObject(1, LocalTime.class));
                }
            } finally {
                conn.rollback();
                ServerEmployeeScheduleService.clearRequest();
            }
        }
    }

    private static int countAssignments(Connection conn, int locationId) throws SQLException {
        try (var query = conn.prepareStatement("SELECT COUNT(*) FROM employee_schedule_assignments WHERE location_id=?")) {
            query.setInt(1, locationId);
            try (var row = query.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        }
    }
}
