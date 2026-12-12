package com.akoma;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static com.akoma.TestDatabase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class DemoTest {
    @Test
    void cleanupFailuresPreserveTheOriginalDemoFailureAndAttemptAllDeletions() throws Exception {
        resetSchema();
        try (var owner = connect(true)) {
            execute(owner, """
                    CREATE FUNCTION akoma.block_demo_session_delete() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        RAISE EXCEPTION 'Forced demo session deletion failure';
                    END;
                    $$
                    """);
            execute(owner, """
                    CREATE TRIGGER block_demo_delete BEFORE DELETE ON akoma.class_session
                    FOR EACH ROW EXECUTE FUNCTION akoma.block_demo_session_delete()
                    """);
        }
        var original = assertThrows(SQLException.class, () -> Demo.demonstrateCrud(applicationDatabase()));
        assertEquals("P0001", original.getSQLState());
        assertTrue(original.getMessage().contains("Forced demo session deletion failure"));
        var suppressed = original.getSuppressed();
        assertEquals(3, suppressed.length);
        assertNotSame(original, suppressed[0]);
        assertEquals("P0001", ((SQLException) suppressed[0]).getSQLState());
        assertEquals("23503", ((SQLException) suppressed[1]).getSQLState());
        assertEquals("23503", ((SQLException) suppressed[2]).getSQLState());
        try (var application = connect(false)) {
            assertEquals(1, id(application, "SELECT count(*) FROM trainer"));
            assertEquals(1, id(application, "SELECT count(*) FROM class_type"));
            assertEquals(1, id(application, "SELECT count(*) FROM class_session"));
        }
    }

    @Test
    void cleanupOnlyFailuresAreThrownAfterAllActionsAreAttempted() {
        var attempts = new ArrayList<String>();
        var sessionFailure = new SQLException("Session cleanup failed");
        var typeFailure = new IllegalStateException("Class cleanup failed");
        var failure = assertThrows(SQLException.class, () -> {
            try (var trainer = new Demo.Cleanup(); var type = new Demo.Cleanup(); var session = new Demo.Cleanup()) {
                trainer.onClose(() -> attempts.add("trainer"));
                type.onClose(() -> {
                    attempts.add("class");
                    throw typeFailure;
                });
                session.onClose(() -> {
                    attempts.add("session");
                    throw sessionFailure;
                });
            }
        });
        assertSame(sessionFailure, failure);
        assertArrayEquals(new Throwable[]{typeFailure}, failure.getSuppressed());
        assertEquals(List.of("session", "class", "trainer"), attempts);
    }

    @Test
    void clearedCleanupDoesNotRepeatCompletedWork() throws Exception {
        var attempts = new ArrayList<String>();
        try (var cleanup = new Demo.Cleanup()) {
            cleanup.onClose(() -> attempts.add("deleted"));
            cleanup.clear();
        }
        assertTrue(attempts.isEmpty());
    }
}
