package com.aether.gateway.sqlite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

public final class SqliteDatabase implements AutoCloseable {

    public static final String FILE_NAME = "aether-lite.db";

    private static final List<String> PRAGMAS = List.of(
            "PRAGMA journal_mode=WAL",
            "PRAGMA synchronous=NORMAL",
            "PRAGMA foreign_keys=ON",
            "PRAGMA busy_timeout=5000");

    private final Connection connection;
    private final ReentrantLock lock = new ReentrantLock();

    private SqliteDatabase(Connection connection) {
        this.connection = connection;
    }

    public static SqliteDatabase open(Path dataDir, List<SqliteMigration> migrations) {
        SqliteDatabase database = new SqliteDatabase(connect(dataDir));
        try {
            database.configure();
            migrations.stream()
                    .sorted(Comparator.comparingInt(SqliteMigration::version))
                    .filter(m -> m.version() > database.schemaVersion())
                    .forEach(database::apply);
            return database;
        } catch (RuntimeException e) {
            database.close();
            throw e;
        }
    }

    private static Connection connect(Path dataDir) {
        try {
            Files.createDirectories(dataDir);
            return DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve(FILE_NAME).toAbsolutePath());
        } catch (IOException | SQLException e) {
            throw new SqliteException("cannot open the lite data file in " + dataDir, e);
        }
    }

    private void configure() {
        read(c -> {
            try (Statement statement = c.createStatement()) {
                for (String pragma : PRAGMAS) {
                    statement.execute(pragma);
                }
            }
            return null;
        });
    }

    private void apply(SqliteMigration migration) {
        write(c -> {
            try (Statement statement = c.createStatement()) {
                statement.executeUpdate(migration.sql());
                statement.executeUpdate("PRAGMA user_version = " + migration.version());
            }
            return null;
        });
    }

    public int schemaVersion() {
        return read(c -> {
            try (Statement statement = c.createStatement(); ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
                rs.next();
                return rs.getInt(1);
            }
        });
    }

    public <T> T read(SqlWork<T> work) {
        lock.lock();
        try {
            return work.apply(connection);
        } catch (SQLException e) {
            throw new SqliteException("lite data read failed", e);
        } finally {
            lock.unlock();
        }
    }

    public <T> T write(SqlWork<T> work) {
        lock.lock();
        try {
            connection.setAutoCommit(false);
            try {
                T result = work.apply(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new SqliteException("lite data write failed", e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException e) {
            throw new SqliteException("cannot close the lite data file", e);
        }
    }
}
