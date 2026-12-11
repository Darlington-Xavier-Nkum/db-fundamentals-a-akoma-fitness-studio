package com.akoma;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.sql.SQLException;
import java.util.List;

import static com.akoma.TestDatabase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class JdbcTest {
    private TrainerDao trainers;
    private ClassTypeDao types;

    @BeforeEach
    void installSchema() throws Exception {
        resetSchema();
        trainers = new TrainerDao(applicationDatabase());
        types = new ClassTypeDao(applicationDatabase());
    }

    @Test
    void trainerCrudReturnsStoredValuesAndAffectedRows() throws Exception {
        Trainer created = trainers.create("O'Connor");
        assertTrue(created.id() > 0);
        assertTrue(created.active());
        assertEquals(created, trainers.findById(created.id()).orElseThrow());
        Trainer updated = new Trainer(created.id(), "Updated trainer", false);
        assertTrue(trainers.update(updated));
        assertEquals(updated, trainers.findById(created.id()).orElseThrow());
        assertEquals(List.of(updated), trainers.findAll());
        assertTrue(trainers.delete(created.id()));
        assertTrue(trainers.findById(created.id()).isEmpty());
        assertFalse(trainers.delete(created.id()));
        try (var application = connect(false)) {
            assertEquals(3, id(application, "SELECT count(*) FROM audit_log WHERE entity_type='trainer' AND record_id=?", created.id()));
            assertEquals("DELETE", text(application, """
                    SELECT operation FROM audit_log WHERE entity_type='trainer' AND record_id=?
                    ORDER BY audit_id DESC LIMIT 1
                    """, created.id()));
        }
    }

    @Test
    void classTypeCrudReturnsStoredValuesAndAffectedRows() throws Exception {
        ClassType created = types.create("Women's Strength");
        assertTrue(created.id() > 0);
        assertTrue(created.active());
        assertEquals(created, types.findById(created.id()).orElseThrow());
        ClassType updated = new ClassType(created.id(), "Updated class", false);
        assertTrue(types.update(updated));
        assertEquals(updated, types.findById(created.id()).orElseThrow());
        assertEquals(List.of(updated), types.findAll());
        assertTrue(types.delete(created.id()));
        assertTrue(types.findById(created.id()).isEmpty());
        assertFalse(types.delete(created.id()));
    }

    @Test
    void missingRecordsReturnEmptyOrFalse() throws Exception {
        assertTrue(trainers.findById(-1).isEmpty());
        assertFalse(trainers.update(new Trainer(-1, "Missing", true)));
        assertFalse(trainers.delete(-1));
        assertTrue(types.findById(-1).isEmpty());
        assertFalse(types.update(new ClassType(-1, "Missing", true)));
        assertFalse(types.delete(-1));
        assertTrue(trainers.findAll().isEmpty());
        assertTrue(types.findAll().isEmpty());
    }

    @Test
    void listsHaveDeterministicIdOrder() throws Exception {
        var firstTrainer = trainers.create("Z trainer");
        var secondTrainer = trainers.create("A trainer");
        var firstType = types.create("Z class");
        var secondType = types.create("A class");
        assertEquals(List.of(firstTrainer, secondTrainer), trainers.findAll());
        assertEquals(List.of(firstType, secondType), types.findAll());
    }

    @Test
    void namesAreParametersRatherThanExecutableSql() throws Exception {
        String payload = "O'Connor'); DROP TABLE akoma.booking; --";
        var trainer = trainers.create(payload);
        var type = types.create(payload);
        assertEquals(payload, trainers.findById(trainer.id()).orElseThrow().name());
        assertEquals(payload, types.findById(type.id()).orElseThrow().name());
        String replacement = "Changed '); DELETE FROM akoma.member; --";
        assertTrue(trainers.update(new Trainer(trainer.id(), replacement, true)));
        assertTrue(types.update(new ClassType(type.id(), replacement, true)));
        assertEquals(replacement, trainers.findById(trainer.id()).orElseThrow().name());
        assertEquals(replacement, types.findById(type.id()).orElseThrow().name());
        try (var application = connect(false)) {
            assertEquals(0, id(application, "SELECT count(*) FROM booking"));
            assertEquals(0, id(application, "SELECT count(*) FROM member"));
        }
    }

    @Test
    void validationErrorsPreserveSqlStateAndDoNotBreakSubsequentCalls() throws Exception {
        assertEquals("23502", assertThrows(SQLException.class, () -> trainers.create(null)).getSQLState());
        assertEquals("23514", assertThrows(SQLException.class, () -> trainers.create("   ")).getSQLState());
        assertEquals("23502", assertThrows(SQLException.class, () -> types.create(null)).getSQLState());
        assertEquals("23514", assertThrows(SQLException.class, () -> types.create("   ")).getSQLState());
        var first = types.create("Unique class");
        assertEquals("23505", assertThrows(SQLException.class, () -> types.create("Unique class")).getSQLState());
        var second = types.create("Another class");
        assertEquals("23505", assertThrows(SQLException.class,
                () -> types.update(new ClassType(second.id(), first.name(), true))).getSQLState());
        assertEquals(second, types.findById(second.id()).orElseThrow());
        assertTrue(trainers.create("Valid after failure").active());
    }

    @Test
    void referencedDeletionFailsAndDeactivationPreservesReferences() throws Exception {
        var trainer = trainers.create("Referenced trainer");
        var type = types.create("Referenced class");
        try (var application = connect(false)) {
            long session = id(application, """
                    INSERT INTO class_session (trainer_id,class_type_id,starts_at,capacity,delivery_mode)
                    VALUES (?,?,'2025-03-01',1,'IN_PERSON') RETURNING session_id
                    """, trainer.id(), type.id());
            assertEquals("23503", assertThrows(SQLException.class, () -> trainers.delete(trainer.id())).getSQLState());
            assertEquals("23503", assertThrows(SQLException.class, () -> types.delete(type.id())).getSQLState());
            assertTrue(trainers.update(new Trainer(trainer.id(), trainer.name(), false)));
            assertTrue(types.update(new ClassType(type.id(), type.name(), false)));
            assertFalse(trainers.findById(trainer.id()).orElseThrow().active());
            assertFalse(types.findById(type.id()).orElseThrow().active());
            assertEquals(trainer.id(), id(application, "SELECT trainer_id FROM class_session WHERE session_id=?", session));
            assertEquals(type.id(), id(application, "SELECT class_type_id FROM class_session WHERE session_id=?", session));
        }
    }
}
