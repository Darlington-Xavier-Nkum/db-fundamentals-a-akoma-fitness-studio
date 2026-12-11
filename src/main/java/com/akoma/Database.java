package com.akoma;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;

public final class Database {
    private final String url;
    private final String user;
    private final String password;

    public Database(String url, String user, String password) {
        this.url = Objects.requireNonNull(url);
        this.user = Objects.requireNonNull(user);
        this.password = Objects.requireNonNull(password);
        if (url.isBlank() || user.isBlank()) {
            throw new IllegalArgumentException("Database URL and user must not be blank");
        }
    }

    public static Database fromEnvironment() {
        String password = System.getenv("AKOMA_APP_PASSWORD");
        if (password == null) {
            throw new IllegalArgumentException("Set AKOMA_APP_PASSWORD");
        }
        return new Database(
                System.getenv().getOrDefault("DB_URL", "jdbc:postgresql://localhost:5432/akoma"),
                System.getenv().getOrDefault("DB_USER", "akoma_app"), password);
    }

    public Connection open() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }
}
