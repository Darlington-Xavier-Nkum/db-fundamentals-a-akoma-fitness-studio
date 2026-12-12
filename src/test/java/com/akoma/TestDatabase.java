package com.akoma;

import org.postgresql.PGConnection;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

final class TestDatabase {
    private static final String DEFAULT_TEST_URL = "jdbc:postgresql://localhost:5432/akoma_test";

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
        String url = env("TEST_DB_URL", DEFAULT_TEST_URL);
        var connection = owner
                ? DriverManager.getConnection(url, env("TEST_DB_USER", "postgres"), env("TEST_DB_PASSWORD", "lab"))
                : applicationDatabase().open();
        connection.setSchema("akoma");
        execute(connection, "SET statement_timeout = '8s'");
        return connection;
    }

    static Database applicationDatabase() {
        return new Database(env("TEST_DB_URL", DEFAULT_TEST_URL),
                "akoma_app", env("AKOMA_APP_PASSWORD", "lab"));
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

    // Execute SQL blocks around the script's three psql copy directives through JDBC.
    static void seed(Connection connection, Map<String, String> overrides) throws Exception {
        var directive = Pattern.compile("\\\\copy (\\w+) FROM '([^']+)' (.+)");
        var buffer = new StringBuilder();
        try (var statement = connection.createStatement()) {
            for (String line : Files.readAllLines(Path.of("sql", "seed.sql"))) {
                if (line.equals("\\set ON_ERROR_STOP on")) continue;
                var copy = directive.matcher(line);
                if (!copy.matches()) {
                    buffer.append(line).append('\n');
                    continue;
                }
                if (!buffer.toString().isBlank()) statement.execute(buffer.toString());
                buffer.setLength(0);
                String csv = overrides.containsKey(copy.group(2)) ? overrides.get(copy.group(2))
                        : Files.readString(Path.of(copy.group(2)));
                try (var reader = new StringReader(csv)) {
                    connection.unwrap(PGConnection.class).getCopyAPI().copyIn(
                            "COPY " + copy.group(1) + " FROM STDIN " + copy.group(3), reader);
                }
            }
            statement.execute(buffer.toString());
        } catch (Exception error) {
            try (var rollback = connection.createStatement()) {
                rollback.execute("ROLLBACK");
            } catch (SQLException rollbackError) {
                error.addSuppressed(rollbackError);
            }
            throw error;
        }
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }
}
