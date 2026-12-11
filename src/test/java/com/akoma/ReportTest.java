package com.akoma;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.akoma.TestDatabase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class ReportTest {
    private List<String> queries;

    @BeforeEach
    void installReports() throws Exception {
        resetSchema();
        try (var owner = connect(true)) {
            seed(owner, Map.of());
            try (var statement = owner.createStatement()) {
                statement.execute(Files.readString(Path.of("sql", "reports.sql")));
            }
        }
        queries = Arrays.stream(Files.readString(Path.of("sql", "queries.sql")).split(";"))
                .filter(query -> !query.isBlank()).toList();
        assertEquals(5, queries.size());
    }

    @Test
    void occupancyIncludesEmptySessionsAndExcludesCancelledBookings() throws Exception {
        try (var application = connect(false)) {
            var result = rows(application, queries.get(0));
            assertEquals(22, result.size());
            assertEquals(92L, result.stream().mapToLong(row -> (Long) row.get("confirmed_bookings")).sum());
            var empty = result.stream().filter(row -> row.get("session_id").equals(1002L)).findFirst().orElseThrow();
            assertEquals(new BigDecimal("0.00"), empty.get("occupancy_percent"));
            long strengthSession = id(application, "SELECT session_id FROM booking WHERE booking_id=94");
            var strength = result.stream().filter(row -> row.get("session_id").equals(strengthSession)).findFirst().orElseThrow();
            assertEquals(8L, strength.get("confirmed_bookings"));
            assertEquals(new BigDecimal("100.00"), strength.get("occupancy_percent"));
            assertTrue(result.stream().allMatch(row -> row.get("evaluated_at") != null));
            assertTrue(result.stream().allMatch(row -> {
                Instant start = ((Timestamp) row.get("starts_at")).toInstant();
                return !start.isBefore(Instant.parse("2025-02-01T00:00:00Z"))
                        && start.isBefore(Instant.parse("2025-03-01T00:00:00Z"));
            }));
        }
    }

    @Test
    void trainerTotalsMatchSourceAndRetainZeroActivity() throws Exception {
        try (var application = connect(false)) {
            var result = rows(application, queries.get(1));
            assertEquals(List.of(44L, 27L, 20L, 1L, 0L),
                    result.stream().map(row -> row.get("confirmed_bookings")).toList());
            assertEquals("Comfort A.", result.get(0).get("name"));
            assertEquals("[Fixture] Unbooked Trainer", result.get(4).get("name"));
        }
    }

    @Test
    void tiedTrainerTotalsShareDenseRankAndInactiveTrainersRemain() throws Exception {
        try (var application = connect(false)) {
            long trainer = id(application, "INSERT INTO trainer (name) VALUES ('Tied trainer') RETURNING trainer_id");
            long session = id(application, """
                    INSERT INTO class_session (class_type_id,trainer_id,starts_at,capacity,delivery_mode)
                    VALUES (1001,?,'2025-02-24 09:00+00',1,'IN_PERSON') RETURNING session_id
                    """, trainer);
            execute(application, "INSERT INTO booking (member_id,session_id) VALUES (1001,?)", session);
            execute(application, "UPDATE trainer SET is_active=false WHERE trainer_id=1002");
            var result = rows(application, queries.get(1));
            assertEquals(6, result.size());
            assertEquals(List.of(1L, 2L, 3L, 4L, 4L, 5L),
                    result.stream().map(row -> row.get("booking_rank")).toList());
            assertEquals(0L, result.get(5).get("confirmed_bookings"));
        }
    }

    @Test
    void inactivityUsesSessionDatesAndIncludesNeverBookedMembers() throws Exception {
        try (var application = connect(false)) {
            Set<Object> emails = rows(application, queries.get(2)).stream()
                    .map(row -> row.get("email")).collect(Collectors.toSet());
            assertEquals(Set.of("kojo.a@example.com", "abena.o@example.com",
                    "fixture.never@example.com", "fixture.gap@example.com"), emails);
        }
    }

    @Test
    void inactivityHonoursBoundariesAndIgnoresCancelledReservations() throws Exception {
        try (var application = connect(false)) {
            long startSession = id(application, """
                    INSERT INTO class_session (class_type_id,trainer_id,starts_at,capacity,delivery_mode)
                    VALUES (1001,1001,'2025-01-30 00:00+00',1,'IN_PERSON') RETURNING session_id
                    """);
            execute(application, "INSERT INTO booking (member_id,session_id) VALUES (1001,?)", startSession);
            execute(application, "INSERT INTO booking (member_id,session_id) VALUES (1002,1004)");
            execute(application, "INSERT INTO booking (member_id,session_id,status) VALUES (1002,1002,'CANCELLED')");
            var inactiveIds = rows(application, queries.get(2)).stream()
                    .map(row -> row.get("member_id")).collect(Collectors.toSet());
            assertFalse(inactiveIds.contains(1001L));
            assertTrue(inactiveIds.contains(1002L));
        }
    }

    @Test
    void kwameHistoryPreservesUnknownBookingTimesAndPlans() throws Exception {
        try (var application = connect(false)) {
            var result = rows(application, queries.get(3));
            assertEquals(List.of(2L, 6L, 12L, 26L, 40L, 48L, 51L, 69L, 74L, 87L),
                    result.stream().map(row -> row.get("booking_id")).toList());
            assertTrue(result.stream().allMatch(row -> row.get("event").equals("IMPORT")));
            assertTrue(result.stream().allMatch(row -> row.get("booked_at") == null));
            assertTrue(result.stream().allMatch(row -> row.get("plan_at_booking") == null));
            assertTrue(result.stream().allMatch(row -> row.get("plan_status").equals("UNKNOWN_TIME")));
        }
    }

    @Test
    void bookingPlanUsesReservationTimeRatherThanSessionTime() throws Exception {
        try (var application = connect(false)) {
            var history = rows(application, "SELECT * FROM booking_history(?) WHERE booking_id=1001", 1003L);
            assertEquals(1, history.size());
            assertEquals("MONTHLY", history.get(0).get("plan_at_booking"));
            assertEquals("KNOWN", history.get(0).get("plan_status"));
            assertEquals("CLASS_PACK", text(application, """
                    SELECT p.plan_name FROM booking b JOIN class_session s USING (session_id)
                    CROSS JOIN LATERAL membership_at(b.member_id,s.starts_at) p WHERE b.booking_id=1001
                    """));
        }
    }

    @Test
    void historyRetrievesMovesCancellationAndReinstatement() throws Exception {
        try (var application = connect(false)) {
            application.setAutoCommit(false);
            execute(application, "SELECT set_config('akoma.actor','Fixture Front Desk',true)");
            execute(application, "UPDATE booking SET session_id=1003 WHERE booking_id=1001");
            execute(application, "UPDATE booking SET status='CANCELLED' WHERE booking_id=1001");
            execute(application, "UPDATE booking SET status='CONFIRMED' WHERE booking_id=1001");
            application.commit();
            var history = rows(application, "SELECT * FROM booking_history(?) WHERE booking_id=1001 ORDER BY event_id", 1003L);
            assertEquals(List.of(1001L, 1003L, 1003L, 1003L),
                    history.stream().map(row -> row.get("session_id")).toList());
            assertEquals(List.of("CONFIRMED", "CONFIRMED", "CANCELLED", "CONFIRMED"),
                    history.stream().map(row -> row.get("status")).toList());
            assertEquals("CANCELLED", history.get(3).get("previous_status"));
            assertEquals(1001L, history.get(1).get("previous_session_id"));
            assertEquals(Instant.parse("2025-02-21T09:00:00Z"),
                    ((Timestamp) history.get(0).get("session_starts_at")).toInstant());
            assertTrue(history.stream().allMatch(row -> row.get("current_session_id").equals(1003L)));
            assertTrue(history.stream().allMatch(row -> row.get("plan_at_booking").equals("MONTHLY")));
            assertTrue(history.subList(1, 4).stream().allMatch(row -> row.get("changed_by").equals("Fixture Front Desk")));
        }
    }

    @Test
    void sessionEditsDoNotRewriteTheTimeAtAnEarlierBookingEvent() throws Exception {
        try (var application = connect(false)) {
            execute(application, "UPDATE class_session SET starts_at='2025-02-23 09:00+00' WHERE session_id=1001");
            var history = rows(application, "SELECT * FROM booking_history(?) WHERE booking_id=1001", 1003L);
            assertEquals(Instant.parse("2025-02-21T09:00:00Z"),
                    ((Timestamp) history.get(0).get("session_starts_at")).toInstant());
            assertEquals(Instant.parse("2025-02-23T09:00:00Z"),
                    ((Timestamp) history.get(0).get("current_session_starts_at")).toInstant());
        }
    }

    @Test
    void historySurvivesDeletionOfAnUnreferencedPreviousSessionAndClassType() throws Exception {
        try (var application = connect(false)) {
            long type = id(application, "INSERT INTO class_type (name) VALUES ('History source') RETURNING class_type_id");
            long source = id(application, """
                    INSERT INTO class_session (class_type_id,trainer_id,starts_at,capacity,delivery_mode)
                    VALUES (?,1001,'2025-02-23 09:00+00',1,'IN_PERSON') RETURNING session_id
                    """, type);
            long booking = id(application, "INSERT INTO booking (member_id,session_id) VALUES (1003,?) RETURNING booking_id", source);
            execute(application, "UPDATE booking SET session_id=1004 WHERE booking_id=?", booking);
            execute(application, "DELETE FROM class_session WHERE session_id=?", source);
            execute(application, "DELETE FROM class_type WHERE class_type_id=?", type);
            var history = rows(application, "SELECT * FROM booking_history(?) WHERE booking_id=? ORDER BY event_id", 1003L, booking);
            assertEquals(2, history.size());
            assertEquals(source, history.get(0).get("session_id"));
            assertEquals("History source", history.get(0).get("class_name"));
            assertEquals(Instant.parse("2025-02-23T09:00:00Z"),
                    ((Timestamp) history.get(0).get("session_starts_at")).toInstant());
            assertEquals(1004L, history.get(1).get("session_id"));
        }
    }

    @Test
    void rolledBackChangesDoNotAppearInHistory() throws Exception {
        try (var application = connect(false)) {
            application.setAutoCommit(false);
            execute(application, "UPDATE booking SET status='CANCELLED' WHERE booking_id=1001");
            application.rollback();
            var history = rows(application, "SELECT * FROM booking_history(?) WHERE booking_id=1001", 1003L);
            assertEquals(1, history.size());
            assertEquals("CONFIRMED", history.get(0).get("status"));
        }
    }

    @Test
    void reconciledCancellationIsAnImportNotAnInventedTransition() throws Exception {
        try (var application = connect(false)) {
            long member = id(application, "SELECT member_id FROM member WHERE email='esi.q@example.com'");
            var history = rows(application, "SELECT * FROM booking_history(?) WHERE booking_id=94", member);
            assertEquals(1, history.size());
            assertEquals("IMPORT", history.get(0).get("event"));
            assertEquals("CANCELLED", history.get(0).get("status"));
            assertNull(history.get(0).get("previous_status"));
        }
    }

    @Test
    void yaaBeforeCoverageReturnsUnknownRatherThanAnAssumedPlan() throws Exception {
        try (var application = connect(false)) {
            var result = rows(application, queries.get(4));
            assertEquals(1, result.size());
            assertEquals("UNKNOWN_HISTORY", result.get(0).get("plan_status"));
            assertNull(result.get(0).get("plan_name"));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "1003,2024-12-31T23:59:59Z,UNKNOWN_HISTORY,-",
            "1003,2025-01-01T00:00:00Z,KNOWN,MONTHLY",
            "1003,2025-01-30T23:59:59Z,KNOWN,MONTHLY",
            "1003,2025-01-31T00:00:00Z,KNOWN,CLASS_PACK",
            "1002,2025-01-15T00:00:00Z,NO_ACTIVE_PLAN,-",
            "1002,2025-01-20T00:00:00Z,NO_ACTIVE_PLAN,-",
            "1002,2025-02-01T00:00:00Z,KNOWN,CLASS_PACK"
    })
    void membershipLookupRespectsCoverageGapsAndPeriodBoundaries(long member, String time,
                                                               String status, String plan) throws Exception {
        try (var application = connect(false)) {
            var result = rows(application, "SELECT * FROM membership_at(?,CAST(? AS timestamptz))", member, time);
            assertEquals(1, result.size());
            assertEquals(status, result.get(0).get("plan_status"));
            assertEquals(plan.equals("-") ? null : plan, result.get(0).get("plan_name"));
        }
    }

    @Test
    void unknownCoverageAndMissingMemberAreNotKnownMembershipGaps() throws Exception {
        try (var application = connect(false)) {
            long member = id(application, "INSERT INTO member (full_name,email) VALUES ('Unknown coverage','unknown-report@example.com') RETURNING member_id");
            assertEquals("UNKNOWN_HISTORY", text(application, "SELECT plan_status FROM membership_at(?,now())", member));
            assertEquals("UNKNOWN_TIME", text(application, "SELECT plan_status FROM membership_at(?,NULL)", member));
            assertTrue(rows(application, "SELECT * FROM membership_at(-1,now())").isEmpty());
        }
    }

    private static List<Map<String, Object>> rows(Connection connection, String sql, Object... arguments) throws Exception {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < arguments.length; i++) statement.setObject(i + 1, arguments[i]);
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<Map<String, Object>>();
                var metadata = result.getMetaData();
                while (result.next()) {
                    var row = new LinkedHashMap<String, Object>();
                    for (int i = 1; i <= metadata.getColumnCount(); i++) {
                        row.put(metadata.getColumnLabel(i), result.getObject(i));
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
    }
}
