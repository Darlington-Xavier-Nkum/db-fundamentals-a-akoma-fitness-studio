package com.akoma;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.akoma.TestDatabase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class SchemaTest {
    @Test
    void installsWithNoExtensionAndAnUnresolvedClientSearchPath() throws Exception {
        try (var owner = connect(true)) {
            assertEquals("akoma_test", text(owner, "SELECT current_database()"));
            execute(owner, "DROP SCHEMA IF EXISTS akoma CASCADE");
            execute(owner, "DROP EXTENSION IF EXISTS btree_gist");
            assertNull(text(owner, "SELECT current_schema()"));
            try (var statement = owner.createStatement()) {
                statement.execute(Files.readString(Path.of("sql", "schema.sql")));
            }
            assertEquals("public", text(owner, """
                    SELECT n.nspname FROM pg_extension e JOIN pg_namespace n ON n.oid=e.extnamespace
                    WHERE e.extname='btree_gist'
                    """));
            assertEquals(10, id(owner, "SELECT count(*) FROM information_schema.tables WHERE table_schema='akoma'"));
        }
    }
}
