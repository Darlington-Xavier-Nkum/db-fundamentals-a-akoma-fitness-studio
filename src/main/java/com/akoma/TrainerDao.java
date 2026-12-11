package com.akoma;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class TrainerDao {
    private final Database database;

    public TrainerDao(Database database) {
        this.database = Objects.requireNonNull(database);
    }

    public Trainer create(String name) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                INSERT INTO akoma.trainer (name) VALUES (?) RETURNING trainer_id,name,is_active
                """)) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("Trainer insert returned no record");
                return read(result);
            }
        }
    }

    public Optional<Trainer> findById(long id) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                SELECT trainer_id,name,is_active FROM akoma.trainer WHERE trainer_id=?
                """)) {
            statement.setLong(1, id);
            try (var result = statement.executeQuery()) {
                return result.next() ? Optional.of(read(result)) : Optional.empty();
            }
        }
    }

    public List<Trainer> findAll() throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                SELECT trainer_id,name,is_active FROM akoma.trainer ORDER BY trainer_id
                """); var result = statement.executeQuery()) {
            var trainers = new ArrayList<Trainer>();
            while (result.next()) trainers.add(read(result));
            return List.copyOf(trainers);
        }
    }

    public boolean update(Trainer trainer) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                UPDATE akoma.trainer SET name=?,is_active=? WHERE trainer_id=?
                """)) {
            statement.setString(1, trainer.name());
            statement.setBoolean(2, trainer.active());
            statement.setLong(3, trainer.id());
            return statement.executeUpdate() == 1;
        }
    }

    public boolean delete(long id) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                DELETE FROM akoma.trainer WHERE trainer_id=?
                """)) {
            statement.setLong(1, id);
            return statement.executeUpdate() == 1;
        }
    }

    private static Trainer read(ResultSet result) throws SQLException {
        return new Trainer(result.getLong("trainer_id"), result.getString("name"), result.getBoolean("is_active"));
    }
}
