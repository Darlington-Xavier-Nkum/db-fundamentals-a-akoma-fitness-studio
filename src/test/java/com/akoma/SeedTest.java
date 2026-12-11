package com.akoma;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.PGConnection;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.regex.Pattern;

import static com.akoma.TestDatabase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class SeedTest {
    @BeforeEach
    void installSchema() throws Exception {
        resetSchema();
    }

    @Test
    void importsReconciledSourceAndLabelledFixtures() throws Exception {
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            assertEquals(14, id(owner, "SELECT count(*) FROM member"));
            assertEquals(3, id(owner, "SELECT count(*) FROM plan"));
            assertEquals(3, id(owner, "SELECT count(*) FROM plan_price"));
            assertEquals(15, id(owner, "SELECT count(*) FROM member_plan"));
            assertEquals(6, id(owner, "SELECT count(*) FROM member_note"));
            assertEquals(5, id(owner, "SELECT count(*) FROM trainer"));
            assertEquals(6, id(owner, "SELECT count(*) FROM class_type"));
            assertEquals(28, id(owner, "SELECT count(*) FROM class_session"));
            assertEquals(100, id(owner, "SELECT count(*) FROM booking"));
            assertEquals(180, id(owner, "SELECT count(*) FROM audit_log"));
            assertEquals(156, id(owner, "SELECT count(*) FROM audit_log WHERE changed_by='source-import'"));
            assertEquals(24, id(owner, "SELECT count(*) FROM audit_log WHERE changed_by='fixture-seed'"));
            assertEquals(1, id(owner, "SELECT count(*) FROM member WHERE email='kwame.o@example.com'"));
            assertEquals("0244332211", text(owner, "SELECT phone FROM member WHERE email='ama.d@example.com'"));
        }
    }

    @Test
    void repairsOnlyTheApprovedBookingsWithoutFabricatingCancellation() throws Exception {
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            assertEquals(0, id(owner, "SELECT count(*) FROM booking WHERE booking_id=95"));
            assertEquals("CONFIRMED", text(owner, "SELECT status FROM booking WHERE booking_id=6"));
            assertEquals("CANCELLED", text(owner, "SELECT status FROM booking WHERE booking_id=94"));
            assertEquals(8, id(owner, """
                    SELECT count(*) FROM booking b JOIN class_session s USING (session_id)
                    WHERE s.session_id=(SELECT session_id FROM booking WHERE booking_id=94)
                        AND b.status='CONFIRMED' AND s.capacity=8
                    """));
            assertEquals(1, id(owner, "SELECT count(*) FROM audit_log WHERE entity_type='booking' AND record_id=94"));
            assertEquals("INSERT", text(owner, "SELECT operation FROM audit_log WHERE entity_type='booking' AND record_id=94"));
            assertEquals("CANCELLED", text(owner, """
                    SELECT new_values->>'status' FROM audit_log WHERE entity_type='booking' AND record_id=94
                    """));
            assertEquals(0, id(owner, """
                    SELECT count(*) FROM (
                        SELECT s.session_id FROM class_session s JOIN booking b USING (session_id)
                        WHERE b.status='CONFIRMED' GROUP BY s.session_id,s.capacity HAVING count(*)>s.capacity
                    ) overfilled
                    """));
        }
    }

    @Test
    void preservesMissingFactsCoverageAndOriginalActors() throws Exception {
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            assertEquals(94, id(owner, "SELECT count(*) FROM booking WHERE booking_id<1000 AND booked_at IS NULL"));
            assertEquals(6, id(owner, "SELECT count(*) FROM member_note WHERE created_at IS NULL AND created_by IS NULL"));
            assertEquals(3, id(owner, "SELECT count(*) FROM plan_price WHERE valid_from IS NULL"));
            assertEquals("Owner", text(owner, """
                    SELECT mp.effective_changed_by FROM member_plan mp JOIN member m USING (member_id)
                    WHERE m.email='yaa.b@example.com'
                    """));
            assertEquals("Front desk (Esi)", text(owner, """
                    SELECT mp.effective_changed_by FROM member_plan mp JOIN member m USING (member_id)
                    WHERE m.email='kwame.o@example.com'
                    """));
            assertEquals("source-import", text(owner, """
                    SELECT a.changed_by FROM audit_log a JOIN member_plan mp ON a.record_id=mp.member_plan_id
                    JOIN member m USING (member_id)
                    WHERE a.entity_type='member_plan' AND m.email='yaa.b@example.com'
                    """));
            assertEquals("2025-02-28", text(owner, """
                    SELECT (plan_history_known_from AT TIME ZONE 'Africa/Accra')::date::text
                    FROM member WHERE email='ama.d@example.com'
                    """));
            assertEquals(0, id(owner, """
                    SELECT count(*) FROM member_plan mp JOIN member m USING (member_id)
                    WHERE m.email='yaa.b@example.com' AND mp.valid_from<='2025-02-01'
                    """));
            assertEquals(0, id(owner, """
                    SELECT count(*) FROM member_plan mp JOIN member m USING (member_id)
                    WHERE mp.valid_from<m.plan_history_known_from
                    """));
        }
    }

    @Test
    void fixturesCoverZeroActivityGapsAndThresholds() throws Exception {
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            assertEquals(0, id(owner, "SELECT count(*) FROM booking WHERE member_id=1001"));
            assertEquals(0, id(owner, """
                    SELECT count(*) FROM member_plan WHERE member_id=1002
                        AND valid_from<='2025-01-20' AND (valid_to IS NULL OR valid_to>'2025-01-20')
                    """));
            assertEquals("MONTHLY", text(owner, """
                    SELECT p.name FROM booking b JOIN member_plan mp USING (member_id)
                    JOIN plan p USING (plan_id) WHERE b.booking_id=1001
                        AND mp.valid_from<=b.booked_at AND (mp.valid_to IS NULL OR mp.valid_to>b.booked_at)
                    """));
            assertEquals("CLASS_PACK", text(owner, """
                    SELECT p.name FROM booking b JOIN class_session s USING (session_id)
                    JOIN member_plan mp USING (member_id) JOIN plan p USING (plan_id)
                    WHERE b.booking_id=1001 AND mp.valid_from<=s.starts_at
                        AND (mp.valid_to IS NULL OR mp.valid_to>s.starts_at)
                    """));
            assertEquals(0, id(owner, """
                    SELECT count(*) FROM booking b JOIN class_session s USING (session_id) WHERE s.trainer_id=1002
                    """));
            assertEquals("VIRTUAL", text(owner, "SELECT delivery_mode FROM class_session WHERE session_id=1002"));
            assertEquals("1004,1005", text(owner, """
                    SELECT string_agg(session_id::text,',' ORDER BY session_id) FROM (
                        SELECT s.session_id FROM class_session s LEFT JOIN booking b
                            ON b.session_id=s.session_id AND b.status='CONFIRMED'
                        WHERE s.starts_at>='2025-03-01' AND s.starts_at<'2025-03-08'
                        GROUP BY s.session_id,s.capacity HAVING count(b.booking_id)*100<50*s.capacity
                    ) underfilled
                    """));
        }
    }

    @Test
    void advancesEveryIdentityPastSeedValues() throws Exception {
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            String[][] identities = {
                    {"member", "member_id", "1003"}, {"member_note", "note_id", "6"},
                    {"plan", "plan_id", "3"}, {"plan_price", "plan_price_id", "3"},
                    {"member_plan", "member_plan_id", "1004"}, {"trainer", "trainer_id", "1002"},
                    {"class_type", "class_type_id", "1001"}, {"class_session", "session_id", "1008"},
                    {"booking", "booking_id", "1006"}
            };
            for (var identity : identities) {
                assertTrue(id(owner, "SELECT nextval(pg_get_serial_sequence(?,?))",
                        "akoma." + identity[0], identity[1]) > Long.parseLong(identity[2]), identity[0]);
            }
        }
    }

    @Test
    void rejectsASecondLoadWithoutChangingRecords() throws Exception {
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            var error = assertThrows(SQLException.class, () -> seed(owner, Map.of()));
            assertEquals("55000", error.getSQLState());
            assertEquals(100, id(owner, "SELECT count(*) FROM booking"));
            assertEquals(180, id(owner, "SELECT count(*) FROM audit_log"));
        }
    }

    @Test
    void applicationCannotRunOwnerImport() throws Exception {
        try (var application = connect(false)) {
            var error = assertThrows(SQLException.class, () -> seed(application, Map.of()));
            assertEquals("42501", error.getSQLState());
            assertEmpty(application);
        }
    }

    @Test
    void conflictingMemberDetailsLeaveNoPartialImport() throws Exception {
        String bookings = Files.readString(Path.of("data", "class_bookings.csv"))
                .replace("2,Kwame Owusu,", "2,Different Name,");
        try (var owner = connect(true)) {
            var error = assertThrows(SQLException.class,
                    () -> seed(owner, Map.of("data/class_bookings.csv", bookings)));
            assertTrue(error.getMessage().contains("Conflicting details"));
            assertEmpty(owner);
        }
    }

    @Test
    void changedDuplicateRequiresReview() throws Exception {
        String bookings = Files.readString(Path.of("data", "class_bookings.csv"))
                .replace("95,Kwame Owusu,KWAME.O@example.com,0201234567,MONTHLY,Pilates,Comfort A.,8,2025-02-04 12:00",
                        "95,Kwame Owusu,KWAME.O@example.com,0201234567,MONTHLY,Pilates,Comfort A.,8,2025-02-04 13:00");
        try (var owner = connect(true)) {
            var error = assertThrows(SQLException.class,
                    () -> seed(owner, Map.of("data/class_bookings.csv", bookings)));
            assertTrue(error.getMessage().contains("duplicate repair"));
            assertEmpty(owner);
        }
    }

    @Test
    void changedStrengthConflictRequiresReview() throws Exception {
        String bookings = Files.readString(Path.of("data", "class_bookings.csv"))
                .replace("94,Esi Quaye,esi.q@example.com,0244880007,CLASS_PACK,Strength,Priscilla O.,8,2025-02-07 12:00",
                        "94,Esi Quaye,esi.q@example.com,0244880007,CLASS_PACK,Yoga,Comfort A.,12,2025-02-25 12:00");
        try (var owner = connect(true)) {
            var error = assertThrows(SQLException.class,
                    () -> seed(owner, Map.of("data/class_bookings.csv", bookings)));
            assertTrue(error.getMessage().contains("capacity repair"));
            assertEmpty(owner);
        }
    }

    @Test
    void conflictingSessionCapacityIsRejected() throws Exception {
        String bookings = Files.readString(Path.of("data", "class_bookings.csv"))
                .replace("MONTHLY,HIIT,Daniel K.,10,2025-02-03 07:00",
                        "MONTHLY,HIIT,Daniel K.,11,2025-02-03 07:00");
        try (var owner = connect(true)) {
            var error = assertThrows(SQLException.class,
                    () -> seed(owner, Map.of("data/class_bookings.csv", bookings)));
            assertTrue(error.getMessage().contains("Conflicting capacities"));
            assertEmpty(owner);
        }
    }

    @Test
    void contradictoryPlanHistoryIsRejected() throws Exception {
        String changes = Files.readString(Path.of("data", "plan_changes.csv"))
                .replace("kwame.o@example.com,PAY_AS_YOU_GO,MONTHLY",
                        "kwame.o@example.com,PAY_AS_YOU_GO,CLASS_PACK");
        try (var owner = connect(true)) {
            var error = assertThrows(SQLException.class,
                    () -> seed(owner, Map.of("data/plan_changes.csv", changes)));
            assertTrue(error.getMessage().contains("Plan changes contradict"));
            assertEmpty(owner);
        }
    }

    @Test
    void lateFixtureFailureRollsBackSourceAndFixtures() throws Exception {
        String bookings = Files.readString(Path.of("data", "class_bookings.csv"))
                .replace("1,Ama Darko,", "1001,Ama Darko,");
        try (var owner = connect(true)) {
            var error = assertThrows(SQLException.class,
                    () -> seed(owner, Map.of("data/class_bookings.csv", bookings)));
            assertEquals("23505", error.getSQLState());
            assertEmpty(owner);
        }
    }

    private static void assertEmpty(Connection connection) throws SQLException {
        assertEquals(0, id(connection, "SELECT count(*) FROM member"));
        assertEquals(0, id(connection, "SELECT count(*) FROM plan"));
        assertEquals(0, id(connection, "SELECT count(*) FROM booking"));
        assertEquals(0, id(connection, "SELECT count(*) FROM audit_log"));
    }

    // Execute SQL blocks around the script's three psql copy directives through JDBC.
    private static void seed(Connection connection, Map<String, String> overrides) throws Exception {
        var directive = Pattern.compile("\\\\copy (\\w+) FROM '([^']+)' (.+)");
        var buffer = new StringBuilder();
        try (var statement = connection.createStatement()) {
            for (String line : Files.readAllLines(Path.of("sql", "seed.sql"))) {
                if (line.equals("\\set ON_ERROR_STOP on")) continue;
                var copy = directive.matcher(line);
                if (!copy.matches()) {
                    buffer.append(line).append('\n');
                    continue;
                }
                if (!buffer.toString().isBlank()) statement.execute(buffer.toString());
                buffer.setLength(0);
                String csv = overrides.containsKey(copy.group(2)) ? overrides.get(copy.group(2))
                        : Files.readString(Path.of(copy.group(2)));
                try (var reader = new StringReader(csv)) {
                    connection.unwrap(PGConnection.class).getCopyAPI().copyIn(
                            "COPY " + copy.group(1) + " FROM STDIN " + copy.group(3), reader);
                }
            }
            statement.execute(buffer.toString());
        } catch (Exception error) {
            try (var rollback = connection.createStatement()) {
                rollback.execute("ROLLBACK");
            } catch (SQLException rollbackError) {
                error.addSuppressed(rollbackError);
            }
            throw error;
        }
    }
}
