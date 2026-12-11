package com.akoma;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class ClassTypeDao {
    private final Database database;

    public ClassTypeDao(Database database) {
        this.database = Objects.requireNonNull(database);
    }

    public ClassType create(String name) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                INSERT INTO akoma.class_type (name) VALUES (?) RETURNING class_type_id,name,is_active
                """)) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("Class type insert returned no record");
                return read(result);
            }
        }
    }

    public Optional<ClassType> findById(long id) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                SELECT class_type_id,name,is_active FROM akoma.class_type WHERE class_type_id=?
                """)) {
            statement.setLong(1, id);
            try (var result = statement.executeQuery()) {
                return result.next() ? Optional.of(read(result)) : Optional.empty();
            }
        }
    }

    public List<ClassType> findAll() throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                SELECT class_type_id,name,is_active FROM akoma.class_type ORDER BY class_type_id
                """); var result = statement.executeQuery()) {
            var types = new ArrayList<ClassType>();
            while (result.next()) types.add(read(result));
            return List.copyOf(types);
        }
    }

    public boolean update(ClassType type) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                UPDATE akoma.class_type SET name=?,is_active=? WHERE class_type_id=?
                """)) {
            statement.setString(1, type.name());
            statement.setBoolean(2, type.active());
            statement.setLong(3, type.id());
            return statement.executeUpdate() == 1;
        }
    }

    public boolean delete(long id) throws SQLException {
        try (var connection = database.open(); var statement = connection.prepareStatement("""
                DELETE FROM akoma.class_type WHERE class_type_id=?
                """)) {
            statement.setLong(1, id);
            return statement.executeUpdate() == 1;
        }
    }

    private static ClassType read(ResultSet result) throws SQLException {
        return new ClassType(result.getLong("class_type_id"), result.getString("name"), result.getBoolean("is_active"));
    }
}
