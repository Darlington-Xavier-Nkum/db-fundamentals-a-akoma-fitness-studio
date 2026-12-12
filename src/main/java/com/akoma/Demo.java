package com.akoma;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

public final class Demo {
    private static final OffsetDateTime FIXTURE_START = OffsetDateTime.parse("2025-03-01T00:00:00Z");
    private static final OffsetDateTime FIXTURE_END = OffsetDateTime.parse("2025-03-08T00:00:00Z");
    private static final BigDecimal FIXTURE_THRESHOLD = BigDecimal.valueOf(50);

    public static void main(String[] args) throws Exception {
        if (args.length != 0 && args.length != 3) {
            throw new IllegalArgumentException("Usage: Demo [windowStart windowEnd thresholdPercent]");
        }
        var start = args.length == 0 ? FIXTURE_START : OffsetDateTime.parse(args[0]);
        var end = args.length == 0 ? FIXTURE_END : OffsetDateTime.parse(args[1]);
        var threshold = args.length == 0 ? FIXTURE_THRESHOLD : new BigDecimal(args[2]);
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

    static void demonstrateCrud(Database database) throws SQLException {
        var trainers = new TrainerDao(database);
        var types = new ClassTypeDao(database);
        String suffix = UUID.randomUUID().toString();
        try (var trainerCleanup = new Cleanup(); var typeCleanup = new Cleanup(); var sessionCleanup = new Cleanup()) {
            var trainer = trainers.create("[Demo] Trainer " + suffix);
            long trainerId = trainer.id();
            trainerCleanup.onClose(() -> trainers.delete(trainerId));
            var type = types.create("[Demo] Class " + suffix);
            long typeId = type.id();
            typeCleanup.onClose(() -> types.delete(typeId));
            System.out.println("Created and read: " + trainers.findById(trainer.id()).orElseThrow());
            System.out.println("Created and read: " + types.findById(type.id()).orElseThrow());
            System.out.printf("Listed %d trainers and %d class types%n", trainers.findAll().size(), types.findAll().size());

            long session = createSession(database, trainerId, typeId);
            sessionCleanup.onClose(() -> deleteSession(database, session));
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
            sessionCleanup.clear();

            trainer = new Trainer(trainer.id(), "[Demo] Updated trainer " + suffix, false);
            type = new ClassType(type.id(), "[Demo] Updated class " + suffix, false);
            if (!trainers.update(trainer) || !types.update(type)) {
                throw new IllegalStateException("Demo update did not affect a record");
            }
            System.out.println("Updated and read: " + trainers.findById(trainer.id()).orElseThrow());
            System.out.println("Updated and read: " + types.findById(type.id()).orElseThrow());
            if (!types.delete(typeId)) throw new IllegalStateException("Demo class deletion did not affect a record");
            typeCleanup.clear();
            if (!trainers.delete(trainerId)) throw new IllegalStateException("Demo trainer deletion did not affect a record");
            trainerCleanup.clear();
            if (types.findById(type.id()).isPresent() || trainers.findById(trainer.id()).isPresent()) {
                throw new IllegalStateException("Deleted demo records remain visible");
            }
            System.out.println("Deleted demo trainer, class type, and session");
        }
    }

    @FunctionalInterface
    interface CleanupAction {
        void run() throws SQLException;
    }

    static final class Cleanup implements AutoCloseable {
        private CleanupAction action;

        void onClose(CleanupAction action) {
            this.action = action;
        }

        void clear() {
            action = null;
        }

        @Override
        public void close() throws SQLException {
            if (action != null) action.run();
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
