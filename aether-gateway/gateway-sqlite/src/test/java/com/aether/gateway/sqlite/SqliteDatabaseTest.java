package com.aether.gateway.sqlite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqliteDatabaseTest {

    private static final List<SqliteMigration> MIGRATIONS = List.of(
            new SqliteMigration(1, "CREATE TABLE note (id INTEGER PRIMARY KEY, body TEXT NOT NULL)"),
            new SqliteMigration(2, "ALTER TABLE note ADD COLUMN author TEXT"));

    @Test
    void createsTheDatabaseFileInsideTheDataDirectory(@TempDir Path dataDir) {
        try (var db = SqliteDatabase.open(dataDir.resolve("nested"), MIGRATIONS)) {
            assertThat(Files.exists(dataDir.resolve("nested").resolve(SqliteDatabase.FILE_NAME))).isTrue();
        }
    }

    @Test
    void runsInWriteAheadLogMode(@TempDir Path dataDir) {
        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS)) {
            assertThat(query(db, "PRAGMA journal_mode")).isEqualTo("wal");
        }
    }

    @Test
    void appliesEveryMigrationAndRecordsTheSchemaVersion(@TempDir Path dataDir) {
        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS)) {
            db.write(c -> c.createStatement().executeUpdate("INSERT INTO note (body, author) VALUES ('hi', 'me')"));

            assertThat(db.schemaVersion()).isEqualTo(2);
        }
    }

    @Test
    void appliesOnlyNewMigrationsOnReopen(@TempDir Path dataDir) {
        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS.subList(0, 1))) {
            db.write(c -> c.createStatement().executeUpdate("INSERT INTO note (body) VALUES ('kept')"));
        }

        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS)) {
            assertThat(db.schemaVersion()).isEqualTo(2);
            assertThat(query(db, "SELECT body FROM note")).isEqualTo("kept");
        }
    }

    @Test
    void aFailedWriteLeavesNothingBehind(@TempDir Path dataDir) {
        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS)) {
            assertThatThrownBy(() -> db.write(c -> {
                c.createStatement().executeUpdate("INSERT INTO note (body) VALUES ('half')");
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class).hasMessage("boom");

            assertThat(query(db, "SELECT count(*) FROM note")).isEqualTo("0");
        }
    }

    @Test
    void aSqlFailureSurfacesAsAnUncheckedSqliteException(@TempDir Path dataDir) {
        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS)) {
            assertThatThrownBy(() -> db.read(c -> c.createStatement().executeQuery("SELECT * FROM missing")))
                    .isInstanceOf(SqliteException.class);
        }
    }

    @Test
    void aBrokenMigrationIsNotRecorded(@TempDir Path dataDir) {
        var broken = List.of(MIGRATIONS.getFirst(), new SqliteMigration(2, "NOT SQL"));

        assertThatThrownBy(() -> SqliteDatabase.open(dataDir, broken)).isInstanceOf(SqliteException.class);

        try (var db = SqliteDatabase.open(dataDir, MIGRATIONS.subList(0, 1))) {
            assertThat(db.schemaVersion()).isEqualTo(1);
        }
    }

    private static String query(SqliteDatabase db, String sql) {
        return db.read(c -> single(c.createStatement().executeQuery(sql)));
    }

    private static String single(ResultSet rs) throws SQLException {
        rs.next();
        return rs.getString(1);
    }
}
