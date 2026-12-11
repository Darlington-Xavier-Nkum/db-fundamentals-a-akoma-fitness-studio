package com.akoma;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;

import static org.junit.jupiter.api.Assertions.*;

final class TestDatabase {
    private TestDatabase() {}

    static void resetSchema() throws Exception {
        try (var connection = connect(true)) {
            assertEquals("akoma_test", text(connection, "SELECT current_database()"),
                    "Tests reset only the dedicated akoma_test database");
            execute(connection, "DROP SCHEMA IF EXISTS akoma CASCADE");
            try (var statement = connection.createStatement()) {
                statement.execute(Files.readString(Path.of("sql", "schema.sql")));
            }
        }
    }

    static Connection connect(boolean owner) throws SQLException {
        String url = env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/akoma_test");
        String user = owner ? env("TEST_DB_USER", "postgres") : "akoma_app";
        String password = env(owner ? "TEST_DB_PASSWORD" : "AKOMA_APP_PASSWORD", "lab");
        var connection = DriverManager.getConnection(url, user, password);
        connection.setSchema("akoma");
        execute(connection, "SET statement_timeout = '8s'");
        return connection;
    }

    private static PreparedStatement prepare(Connection connection, String sql, Object... arguments) throws SQLException {
        var statement = connection.prepareStatement(sql);
        try {
            for (int i = 0; i < arguments.length; i++) statement.setObject(i + 1, arguments[i]);
            return statement;
        } catch (SQLException error) {
            statement.close();
            throw error;
        }
    }

    static void execute(Connection connection, String sql, Object... arguments) throws SQLException {
        try (var statement = prepare(connection, sql, arguments)) {
            statement.execute();
        }
    }

    static long id(Connection connection, String sql, Object... arguments) throws SQLException {
        try (var statement = prepare(connection, sql, arguments); var result = statement.executeQuery()) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }

    static String text(Connection connection, String sql, Object... arguments) throws SQLException {
        try (var statement = prepare(connection, sql, arguments); var result = statement.executeQuery()) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    static Timestamp time(Connection connection, String sql, Object... arguments) throws SQLException {
        try (var statement = prepare(connection, sql, arguments); var result = statement.executeQuery()) {
            assertTrue(result.next());
            return result.getTimestamp(1);
        }
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }
}
