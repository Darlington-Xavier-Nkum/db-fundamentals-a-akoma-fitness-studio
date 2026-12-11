package com.akoma;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class UnderfilledSessionReport {
    private static final String SQL = """
            WITH occupancy AS (
                SELECT s.session_id, ct.name AS class_name, t.name AS trainer_name, s.starts_at,
                    s.delivery_mode, s.capacity, count(b.booking_id) AS confirmed_bookings
                FROM akoma.class_session s
                JOIN akoma.class_type ct USING (class_type_id)
                JOIN akoma.trainer t USING (trainer_id)
                LEFT JOIN akoma.booking b ON b.session_id=s.session_id AND b.status='CONFIRMED'
                WHERE s.starts_at>=? AND s.starts_at<?
                GROUP BY s.session_id,ct.name,t.name,s.starts_at,s.delivery_mode,s.capacity
            )
            SELECT session_id,class_name,trainer_name,starts_at,delivery_mode,capacity,confirmed_bookings,
                capacity-confirmed_bookings AS remaining_places,
                round(100.0*confirmed_bookings/capacity,2) AS occupancy_percent
            FROM occupancy
            WHERE confirmed_bookings*100<CAST(? AS numeric)*capacity
            ORDER BY 100.0*confirmed_bookings/capacity,starts_at,session_id
            """;

    private final Database database;

    public UnderfilledSessionReport(Database database) {
        this.database = Objects.requireNonNull(database);
    }

    public record Row(long sessionId, String className, String trainerName, OffsetDateTime startsAt,
                      String deliveryMode, int capacity, long confirmedBookings, long remainingPlaces,
                      BigDecimal occupancyPercent) {}

    public List<Row> find(OffsetDateTime start, OffsetDateTime end, BigDecimal threshold) throws SQLException {
        if (start == null || end == null || threshold == null) {
            throw new IllegalArgumentException("Window and threshold are required");
        }
        if (!end.isAfter(start)) throw new IllegalArgumentException("Window end must follow start");
        if (threshold.signum() <= 0 || threshold.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("Threshold must be greater than 0 and at most 100");
        }
        try (var connection = database.open(); var statement = connection.prepareStatement(SQL)) {
            statement.setObject(1, start);
            statement.setObject(2, end);
            statement.setBigDecimal(3, threshold);
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<Row>();
                while (result.next()) {
                    rows.add(new Row(result.getLong("session_id"), result.getString("class_name"),
                            result.getString("trainer_name"), result.getObject("starts_at", OffsetDateTime.class),
                            result.getString("delivery_mode"), result.getInt("capacity"),
                            result.getLong("confirmed_bookings"), result.getLong("remaining_places"),
                            result.getBigDecimal("occupancy_percent")));
                }
                return List.copyOf(rows);
            }
        }
    }
}
