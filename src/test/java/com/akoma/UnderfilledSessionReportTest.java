package com.akoma;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static com.akoma.TestDatabase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class UnderfilledSessionReportTest {
    private static final OffsetDateTime START = OffsetDateTime.parse("2025-03-01T00:00:00Z");
    private static final OffsetDateTime END = OffsetDateTime.parse("2025-03-08T00:00:00Z");
    private UnderfilledSessionReport report;

    @BeforeEach
    void installData() throws Exception {
        resetSchema();
        try (var owner = connect(true)) {
            seed(owner, Map.of());
        }
        report = new UnderfilledSessionReport(applicationDatabase());
    }

    @Test
    void includesEmptyAndUnderfilledSessionsButNotThresholdEquality() throws Exception {
        var result = report.find(START, END, new BigDecimal("50"));
        assertEquals(List.of(1004L, 1005L), result.stream().map(UnderfilledSessionReport.Row::sessionId).toList());
        assertEquals(0, result.get(0).confirmedBookings());
        assertEquals(4, result.get(0).remainingPlaces());
        assertEquals(new BigDecimal("0.00"), result.get(0).occupancyPercent());
        assertEquals(1, result.get(1).confirmedBookings());
        assertEquals(3, result.get(1).remainingPlaces());
        assertEquals(new BigDecimal("25.00"), result.get(1).occupancyPercent());
        assertEquals("[Fixture] Mobility", result.get(1).className());
        assertEquals("[Fixture] Trainer", result.get(1).trainerName());
        assertEquals("IN_PERSON", result.get(1).deliveryMode());
    }

    @Test
    void fullSessionsAreExcludedAtOneHundredPercent() throws Exception {
        var result = report.find(START, END, new BigDecimal("100"));
        assertEquals(List.of(1004L, 1005L, 1006L), result.stream().map(UnderfilledSessionReport.Row::sessionId).toList());
    }

    @Test
    void windowIsInclusiveAtStartAndExclusiveAtEndAcrossOffsets() throws Exception {
        var result = report.find(START.withOffsetSameInstant(java.time.ZoneOffset.ofHours(2)),
                END.withOffsetSameInstant(java.time.ZoneOffset.ofHours(-5)), new BigDecimal("50"));
        assertEquals(List.of(1004L, 1005L), result.stream().map(UnderfilledSessionReport.Row::sessionId).toList());
        assertEquals(START.toInstant(), result.get(0).startsAt().toInstant());
    }

    @Test
    void reportsCurrentConfirmedCountsAfterCancellation() throws Exception {
        try (var application = connect(false)) {
            execute(application, "UPDATE booking SET status='CANCELLED' WHERE booking_id=1002");
        }
        var result = report.find(START, END, new BigDecimal("50"));
        assertEquals(List.of(1004L, 1005L), result.stream().map(UnderfilledSessionReport.Row::sessionId).toList());
        assertEquals(0, result.get(1).confirmedBookings());
        assertEquals(4, result.get(1).remainingPlaces());
    }

    @Test
    void filtersBeforeRoundingTheDisplayedPercentage() throws Exception {
        var start = OffsetDateTime.parse("2025-04-01T00:00:00Z");
        var end = start.plusDays(7);
        try (var application = connect(false)) {
            long session = addSession(application, start, 3);
            execute(application, "INSERT INTO booking (member_id,session_id) VALUES (1003,?)", session);
        }
        assertTrue(report.find(start, end, new BigDecimal("33.3333")).isEmpty());
        assertEquals(new BigDecimal("33.33"), report.find(start, end, new BigDecimal("33.334")).get(0).occupancyPercent());
    }

    @Test
    void sortsByOccupancyBeforeDisplayRounding() throws Exception {
        var start = OffsetDateTime.parse("2025-04-01T00:00:00Z");
        long higher;
        long lower;
        try (var application = connect(false)) {
            higher = addSession(application, start, 400);
            lower = addSession(application, start.plusDays(1), 401);
            execute(application, "INSERT INTO booking (member_id,session_id) VALUES (1003,?),(1003,?)", higher, lower);
        }
        var result = report.find(start, start.plusDays(7), BigDecimal.ONE);
        assertEquals(List.of(lower, higher), result.stream().map(UnderfilledSessionReport.Row::sessionId).toList());
        assertEquals(new BigDecimal("0.25"), result.get(0).occupancyPercent());
        assertEquals(new BigDecimal("0.25"), result.get(1).occupancyPercent());
    }

    @Test
    void rejectsMissingOrInvalidParameters() {
        assertThrows(IllegalArgumentException.class, () -> report.find(null, END, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> report.find(START, null, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> report.find(START, END, null));
        assertThrows(IllegalArgumentException.class, () -> report.find(START, START, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> report.find(END, START, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> report.find(START, END, BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> report.find(START, END, new BigDecimal("-1")));
        assertThrows(IllegalArgumentException.class, () -> report.find(START, END, new BigDecimal("100.01")));
    }

    @Test
    void emptyWindowReturnsNoRecords() throws Exception {
        assertTrue(report.find(END.plusYears(1), END.plusYears(1).plusDays(1), new BigDecimal("50")).isEmpty());
    }

    private static long addSession(java.sql.Connection connection, OffsetDateTime start, int capacity) throws Exception {
        return id(connection, """
                INSERT INTO class_session (class_type_id,trainer_id,starts_at,capacity,delivery_mode)
                VALUES (1001,1001,?,?,'IN_PERSON') RETURNING session_id
                """, start, capacity);
    }
}
