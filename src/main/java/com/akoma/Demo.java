package com.akoma;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

public final class Demo {
    public static void main(String[] args) throws Exception {
        if (args.length != 0 && args.length != 3) {
            throw new IllegalArgumentException("Usage: Demo [windowStart windowEnd thresholdPercent]");
        }
        var start = OffsetDateTime.parse(args.length == 0 ? "2025-03-01T00:00:00Z" : args[0]);
        var end = OffsetDateTime.parse(args.length == 0 ? "2025-03-08T00:00:00Z" : args[1]);
        var threshold = new BigDecimal(args.length == 0 ? "50" : args[2]);
        var database = Database.fromEnvironment();
        var report = new UnderfilledSessionReport(database).find(start, end, threshold);

        demonstrateCrud(database);
        System.out.printf("Underfilled sessions [%s, %s), below %s%%%n", start, end, threshold.toPlainString());
        for (var row : report) {
            System.out.printf("%d | %s | %s | %d/%d booked | %s%% | %d places left%n",
                    row.sessionId(), row.className(), row.startsAt(), row.confirmedBookings(),
                    row.capacity(), row.occupancyPercent().toPlainString(), row.remainingPlaces());
        }
    }

    private static void demonstrateCrud(Database database) throws SQLException {
        var trainers = new TrainerDao(database);
        var types = new ClassTypeDao(database);
        Trainer trainer = null;
        ClassType type = null;
        Long session = null;
        String suffix = UUID.randomUUID().toString();
        try {
            trainer = trainers.create("[Demo] Trainer " + suffix);
            type = types.create("[Demo] Class " + suffix);
            System.out.println("Created and read: " + trainers.findById(trainer.id()).orElseThrow());
            System.out.println("Created and read: " + types.findById(type.id()).orElseThrow());
            System.out.printf("Listed %d trainers and %d class types%n", trainers.findAll().size(), types.findAll().size());

            session = createSession(database, trainer.id(), type.id());
            try {
                trainers.delete(trainer.id());
                throw new IllegalStateException("Referenced trainer deletion was accepted");
            } catch (SQLException error) {
                if (!"23503".equals(error.getSQLState())) throw error;
                System.out.println("Referenced trainer deletion rejected");
            }
            try {
                types.delete(type.id());
                throw new IllegalStateException("Referenced class-type deletion was accepted");
            } catch (SQLException error) {
                if (!"23503".equals(error.getSQLState())) throw error;
                System.out.println("Referenced class-type deletion rejected");
            }
            deleteSession(database, session);
            session = null;

            trainer = new Trainer(trainer.id(), "[Demo] Updated trainer " + suffix, false);
            type = new ClassType(type.id(), "[Demo] Updated class " + suffix, false);
            if (!trainers.update(trainer) || !types.update(type)) {
                throw new IllegalStateException("Demo update did not affect a record");
            }
            System.out.println("Updated and read: " + trainers.findById(trainer.id()).orElseThrow());
            System.out.println("Updated and read: " + types.findById(type.id()).orElseThrow());
            if (!types.delete(type.id()) || !trainers.delete(trainer.id())) {
                throw new IllegalStateException("Demo deletion did not affect a record");
            }
            if (types.findById(type.id()).isPresent() || trainers.findById(trainer.id()).isPresent()) {
                throw new IllegalStateException("Deleted demo records remain visible");
            }
            type = null;
            trainer = null;
            System.out.println("Deleted demo trainer, class type, and session");
        } finally {
            if (session != null) deleteSession(database, session);
            if (type != null) types.delete(type.id());
            if (trainer != null) trainers.delete(trainer.id());
        }
    }

    private static long createSession(Database database, long trainer, long type) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                INSERT INTO akoma.class_session (trainer_id,class_type_id,starts_at,capacity,delivery_mode)
                VALUES (?,?,?,1,'IN_PERSON') RETURNING session_id
                """)) {
            statement.setLong(1, trainer);
            statement.setLong(2, type);
            statement.setObject(3, OffsetDateTime.now(ZoneOffset.UTC).plusDays(1));
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("Demo session insert returned no record");
                return result.getLong(1);
            }
        }
    }

    private static void deleteSession(Database database, long session) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                DELETE FROM akoma.class_session WHERE session_id=?
                """)) {
            statement.setLong(1, session);
            statement.executeUpdate();
        }
    }
}
