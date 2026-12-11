package com.akoma;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static com.akoma.TestDatabase.*;

@Timeout(20)
class DatabaseTest {
    @BeforeAll
    static void installSchema() throws Exception {
        resetSchema();
    }

    @Test
    void initialCoverageRequiresEvidence() throws Exception {
        try (var connection = connect(false)) {
            rejects(connection, "23514", """
                    INSERT INTO member (full_name,email,plan_history_known_from)
                    VALUES ('Coverage check',?,'2010-01-01')
                    """, email());
            long member = member(connection);
            rejects(connection, "23514", """
                    UPDATE member SET plan_history_known_from='2010-01-01' WHERE member_id=?
                    """, member);
        }
    }

    @Test
    void initialCoverageRetainsEvidence() throws Exception {
        try (var connection = connect(false)) {
            connection.setAutoCommit(false);
            execute(connection, "SELECT set_config('akoma.coverage_evidence',?,true)", "Registration record 17");
            long member = id(connection, """
                    INSERT INTO member (full_name,email,plan_history_known_from)
                    VALUES ('Coverage check',?,'2025-01-01') RETURNING member_id
                    """, email());
            connection.commit();
            assertEquals("Registration record 17", text(connection, """
                    SELECT new_values->>'_coverage_evidence' FROM audit_log
                    WHERE entity_type='member' AND record_id=? ORDER BY audit_id DESC LIMIT 1
                    """, member));
            rejects(connection, "23514", """
                    UPDATE member SET plan_history_known_from='2024-01-01' WHERE member_id=?
                    """, member);
            connection.rollback();
        }
    }

    @Test
    void applicationCannotImpersonateSourceImporter() throws Exception {
        try (var connection = connect(false)) {
            connection.setAutoCommit(false);
            execute(connection, "SELECT set_config('akoma.import','on',true)");
            rejects(connection, "23514", """
                    INSERT INTO member (full_name,email,plan_history_known_from)
                    VALUES ('Forged import',?,'2010-01-01')
                    """, email());
            connection.rollback();
        }
    }

    @Test
    void applicationImportFlagCannotOverrideBookingTime() throws Exception {
        try (var connection = connect(false)) {
            long member = member(connection);
            long session = session(connection, 1);
            connection.setAutoCommit(false);
            execute(connection, "SELECT set_config('akoma.import','on',true)");
            Instant before = time(connection, "SELECT clock_timestamp()").toInstant();
            long booking = id(connection, """
                    INSERT INTO booking (member_id,session_id,booked_at)
                    VALUES (?,?,'2035-01-01') RETURNING booking_id
                    """, member, session);
            Instant after = time(connection, "SELECT clock_timestamp()").toInstant();
            Instant recorded = time(connection, "SELECT booked_at FROM booking WHERE booking_id=?", booking).toInstant();
            assertFalse(recorded.isBefore(before));
            assertFalse(recorded.isAfter(after));
            connection.rollback();
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"2035-01-01", "2010-01-01"})
    void databaseAssignsBookingCreationTime(String suppliedTime) throws Exception {
        try (var connection = connect(false)) {
            long member = member(connection);
            long session = session(connection, 1);
            Instant before = time(connection, "SELECT clock_timestamp()").toInstant();
            long booking = id(connection, """
                    INSERT INTO booking (member_id,session_id,booked_at)
                    VALUES (?,?,CAST(? AS timestamptz)) RETURNING booking_id
                    """, member, session, suppliedTime);
            Instant after = time(connection, "SELECT clock_timestamp()").toInstant();
            Instant recorded = time(connection, "SELECT booked_at FROM booking WHERE booking_id=?", booking).toInstant();
            assertFalse(recorded.isBefore(before));
            assertFalse(recorded.isAfter(after));
            assertEquals(time(connection, "SELECT booked_at FROM booking WHERE booking_id=?", booking),
                    time(connection, """
                            SELECT (new_values->>'booked_at')::timestamptz FROM audit_log
                            WHERE entity_type='booking' AND record_id=? ORDER BY audit_id LIMIT 1
                            """, booking));
        }
    }

    @Test
    void importerPreservesKnownAndUnknownCreationTimes() throws Exception {
        try (var owner = connect(true)) {
            long first = member(owner);
            long second = member(owner);
            long session = session(owner, 2);
            owner.setAutoCommit(false);
            execute(owner, "SELECT set_config('akoma.import','on',true)");
            long known = id(owner, """
                    INSERT INTO booking (member_id,session_id,booked_at)
                    VALUES (?,?,'2025-02-01 09:00+00') RETURNING booking_id
                    """, first, session);
            long unknown = id(owner, """
                    INSERT INTO booking (member_id,session_id,booked_at)
                    VALUES (?,?,NULL) RETURNING booking_id
                    """, second, session);
            owner.commit();
            assertEquals(Instant.parse("2025-02-01T09:00:00Z"),
                    time(owner, "SELECT booked_at FROM booking WHERE booking_id=?", known).toInstant());
            assertNull(time(owner, "SELECT booked_at FROM booking WHERE booking_id=?", unknown));
            try (var application = connect(false)) {
                execute(application, "UPDATE booking SET status='CANCELLED' WHERE booking_id=?", unknown);
                assertNull(time(application, "SELECT booked_at FROM booking WHERE booking_id=?", unknown));
            }
        }
    }

    @Test
    void importerPreservesMembershipActorSeparately() throws Exception {
        try (var owner = connect(true)) {
            owner.setAutoCommit(false);
            execute(owner, "SELECT set_config('akoma.import','on',true)");
            execute(owner, "SELECT set_config('akoma.actor','seed-import',true)");
            long member = id(owner, """
                    INSERT INTO member (full_name,email,plan_history_known_from)
                    VALUES ('Imported member',?,'2025-02-14') RETURNING member_id
                    """, email());
            long plan = plan(owner);
            long period = id(owner, """
                    INSERT INTO member_plan (member_id,plan_id,valid_from,effective_changed_by)
                    VALUES (?,?,'2025-02-14','Owner') RETURNING member_plan_id
                    """, member, plan);
            owner.commit();
            assertEquals("Owner", text(owner, """
                    SELECT new_values->>'effective_changed_by' FROM audit_log
                    WHERE entity_type='member_plan' AND record_id=?
                    """, period));
            assertEquals("seed-import", text(owner, """
                    SELECT changed_by FROM audit_log WHERE entity_type='member_plan' AND record_id=?
                    """, period));
        }
    }

    @Test
    void failedMovePreservesAssociationAndAudit() throws Exception {
        try (var connection = connect(false)) {
            long source = session(connection, 1);
            long target = session(connection, 1);
            long booking = book(connection, member(connection), source, "CONFIRMED");
            book(connection, member(connection), target, "CONFIRMED");
            long entries = id(connection, "SELECT count(*) FROM audit_log WHERE entity_type='booking' AND record_id=?", booking);
            rejects(connection, "23514", "UPDATE booking SET session_id=? WHERE booking_id=?", target, booking);
            assertEquals(source, id(connection, "SELECT session_id FROM booking WHERE booking_id=?", booking));
            assertEquals(entries, id(connection, "SELECT count(*) FROM audit_log WHERE entity_type='booking' AND record_id=?", booking));
        }
    }

    @Test
    void multirowOverbookingRollsBackRowsAndAudit() throws Exception {
        try (var connection = connect(false)) {
            long first = member(connection);
            long second = member(connection);
            long session = session(connection, 1);
            long entries = id(connection, "SELECT count(*) FROM audit_log");
            rejects(connection, "23514", """
                    INSERT INTO booking (member_id,session_id) VALUES (?,?),(?,?)
                    """, first, session, second, session);
            assertEquals(0, occupancy(connection, session));
            assertEquals(entries, id(connection, "SELECT count(*) FROM audit_log"));
        }
    }

    @Test
    void cancellationAndReinstatementRetainOriginalTime() throws Exception {
        try (var connection = connect(false)) {
            long session = session(connection, 1);
            long booking = book(connection, member(connection), session, "CONFIRMED");
            Timestamp original = time(connection, "SELECT booked_at FROM booking WHERE booking_id=?", booking);
            execute(connection, "UPDATE booking SET status='CANCELLED' WHERE booking_id=?", booking);
            assertEquals(0, occupancy(connection, session));
            execute(connection, "UPDATE booking SET status='CONFIRMED' WHERE booking_id=?", booking);
            assertEquals(original, time(connection, "SELECT booked_at FROM booking WHERE booking_id=?", booking));
            rejects(connection, "23514", "UPDATE booking SET booked_at='2035-01-01' WHERE booking_id=?", booking);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {Connection.TRANSACTION_REPEATABLE_READ,
            Connection.TRANSACTION_SERIALIZABLE, Connection.TRANSACTION_READ_UNCOMMITTED})
    void unsupportedBookingIsolationIsRejected(int isolation) throws Exception {
        try (var connection = connect(false)) {
            long member = member(connection);
            long session = session(connection, 1);
            connection.setTransactionIsolation(isolation);
            connection.setAutoCommit(false);
            rejects(connection, "0A000", "INSERT INTO booking (member_id,session_id) VALUES (?,?)", member, session);
            connection.rollback();
        }
    }

    @Test
    void auditPermissionsAndRollbackHold() throws Exception {
        try (var connection = connect(false)) {
            rejects(connection, "42501", "DELETE FROM audit_log");
            rejects(connection, "42501", "TRUNCATE audit_log");
            rejects(connection, "42501", "ALTER TABLE booking DISABLE TRIGGER ALL");
            long before = id(connection, "SELECT count(*) FROM audit_log");
            connection.setAutoCommit(false);
            execute(connection, "INSERT INTO trainer (name) VALUES ('Rollback check')");
            connection.rollback();
            assertEquals(before, id(connection, "SELECT count(*) FROM audit_log"));
        }
    }

    @Test
    void lastPlaceRequestsCannotBothSucceed() throws Exception {
        try (var setup = connect(false)) {
            long session = session(setup, 1);
            race("INSERT INTO booking (member_id,session_id) VALUES (?,?)", new Object[]{member(setup), session},
                    "INSERT INTO booking (member_id,session_id) VALUES (?,?)", new Object[]{member(setup), session}, "23514");
            assertEquals(1, occupancy(setup, session));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void bookingAndCapacityReductionCoordinate(boolean bookingFirst) throws Exception {
        try (var setup = connect(false)) {
            long session = session(setup, 8);
            for (int i = 0; i < 7; i++) book(setup, member(setup), session, "CONFIRMED");
            String insert = "INSERT INTO booking (member_id,session_id) VALUES (?,?)";
            String reduce = "UPDATE class_session SET capacity=7 WHERE session_id=?";
            Object[] insertArgs = {member(setup), session};
            Object[] reduceArgs = {session};
            if (bookingFirst) race(insert, insertArgs, reduce, reduceArgs, "23514");
            else race(reduce, reduceArgs, insert, insertArgs, "23514");
            assertTrue(occupancy(setup, session) <= id(setup, "SELECT capacity FROM class_session WHERE session_id=?", session));
        }
    }

    @Test
    void concurrentReinstatementsCompeteForLastPlace() throws Exception {
        try (var setup = connect(false)) {
            long session = session(setup, 1);
            long first = book(setup, member(setup), session, "CANCELLED");
            long second = book(setup, member(setup), session, "CANCELLED");
            String reinstate = "UPDATE booking SET status='CONFIRMED' WHERE booking_id=?";
            race(reinstate, new Object[]{first}, reinstate, new Object[]{second}, "23514");
            assertEquals(1, occupancy(setup, session));
            assertEquals("CANCELLED", text(setup, "SELECT status FROM booking WHERE booking_id=?", second));
        }
    }

    @Test
    void cancellationReleasesCapacityToWaitingBooking() throws Exception {
        try (var setup = connect(false)) {
            long session = session(setup, 1);
            long booking = book(setup, member(setup), session, "CONFIRMED");
            race("UPDATE booking SET status='CANCELLED' WHERE booking_id=?", new Object[]{booking},
                    "INSERT INTO booking (member_id,session_id) VALUES (?,?)", new Object[]{member(setup), session}, "OK");
            assertEquals(1, occupancy(setup, session));
        }
    }

    @Test
    void opposingMovesCoordinateBothSessions() throws Exception {
        try (var setup = connect(false)) {
            long firstSession = session(setup, 2);
            long secondSession = session(setup, 2);
            long first = book(setup, member(setup), firstSession, "CONFIRMED");
            long second = book(setup, member(setup), secondSession, "CONFIRMED");
            String move = "UPDATE booking SET session_id=? WHERE booking_id=?";
            race(move, new Object[]{secondSession, first}, move, new Object[]{firstSession, second}, "OK");
            assertEquals(secondSession, id(setup, "SELECT session_id FROM booking WHERE booking_id=?", first));
            assertEquals(firstSession, id(setup, "SELECT session_id FROM booking WHERE booking_id=?", second));
            assertEquals(1, occupancy(setup, firstSession));
            assertEquals(1, occupancy(setup, secondSession));
        }
    }

    private static void race(String firstSql, Object[] firstArgs, String secondSql, Object[] secondArgs,
                             String expected) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (var first = connect(false); var second = connect(false); var observer = connect(true)) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            long pid = id(second, "SELECT pg_backend_pid()");
            execute(first, firstSql, firstArgs);
            var started = new CountDownLatch(1);
            var future = executor.submit(() -> {
                started.countDown();
                try {
                    execute(second, secondSql, secondArgs);
                    second.commit();
                    return "OK";
                } catch (SQLException error) {
                    second.rollback();
                    return error.getSQLState();
                }
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            Instant deadline = Instant.now().plus(Duration.ofSeconds(3));
            boolean blocked = false;
            while (Instant.now().isBefore(deadline)) {
                if (id(observer, "SELECT cardinality(pg_blocking_pids(CAST(? AS integer)))", pid) > 0) {
                    blocked = true;
                    break;
                }
                Thread.sleep(10);
            }
            if (!blocked) {
                first.rollback();
                fail("Competing transaction did not wait for the session lock");
            }
            first.commit();
            assertEquals(expected, future.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private static void rejects(Connection connection, String state, String sql, Object... arguments) {
        var error = assertThrows(SQLException.class, () -> execute(connection, sql, arguments));
        assertEquals(state, error.getSQLState());
    }

    private static long member(Connection connection) throws SQLException {
        return id(connection, "INSERT INTO member (full_name,email) VALUES ('Test member',?) RETURNING member_id", email());
    }

    private static long plan(Connection connection) throws SQLException {
        return id(connection, "INSERT INTO plan (name,billing_basis) VALUES (?,'MONTHLY') RETURNING plan_id", UUID.randomUUID().toString());
    }

    private static long session(Connection connection, int capacity) throws SQLException {
        long trainer = id(connection, "INSERT INTO trainer (name) VALUES ('Test trainer') RETURNING trainer_id");
        long type = id(connection, "INSERT INTO class_type (name) VALUES (?) RETURNING class_type_id", UUID.randomUUID().toString());
        return id(connection, """
                INSERT INTO class_session (class_type_id,trainer_id,starts_at,capacity,delivery_mode)
                VALUES (?,?,'2025-02-10 10:00+00',?,'IN_PERSON') RETURNING session_id
                """, type, trainer, capacity);
    }

    private static long book(Connection connection, long member, long session, String status) throws SQLException {
        return id(connection, "INSERT INTO booking (member_id,session_id,status) VALUES (?,?,?) RETURNING booking_id",
                member, session, status);
    }

    private static long occupancy(Connection connection, long session) throws SQLException {
        return id(connection, "SELECT count(*) FROM booking WHERE session_id=? AND status='CONFIRMED'", session);
    }

    private static String email() {
        return UUID.randomUUID() + "@example.com";
    }

}
