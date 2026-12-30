package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;

/** The request log on a real Postgres, at rates and in quantities a busy gateway writes. */
@Timeout(180)
class RequestLogKeepsEveryRowIntegrationTest {

    private static final UUID ANONYMOUS_KEY = UUID.fromString("00000000-0000-0000-0000-000000000000");
    private static final int ROWS_PER_SECOND = 20_000;

    private static PostgreSQLContainer<?> postgres;
    private static HikariDataSource dataSource;
    private static JdbcClient jdbcClient;

    @BeforeAll
    static void startPostgres() {
        postgres = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
        postgres.start();
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(postgres.getJdbcUrl());
        dataSource.setUsername(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        Path migrations = Path.of("../../db/migrations").toAbsolutePath().normalize();
        Flyway.configure().dataSource(dataSource).locations("filesystem:" + migrations).load().migrate();
        jdbcClient = JdbcClient.create(dataSource);
    }

    @AfterAll
    static void stopPostgres() {
        dataSource.close();
        postgres.stop();
    }

    @BeforeEach
    void emptyTable() {
        jdbcClient.sql("TRUNCATE request_log").update();
    }

    @Test
    void everyRowOfALoadFasterThanOneInsertPerRowIsWritten() {
        JdbcRequestLogWriter writer = new JdbcRequestLogWriter(jdbcClient);
        int rows = 40_000;
        long start = System.nanoTime();
        for (int i = 0; i < rows; i++) {
            LockSupport.parkNanos(start + i * 1_000_000_000L / ROWS_PER_SECOND - System.nanoTime());
            writer.log(row());
        }
        waitForRows(rows);
        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(rows);
    }

    @Test
    void whatIsQueuedWhenTheWriterStopsIsWritten() {
        JdbcRequestLogWriter writer = new JdbcRequestLogWriter(jdbcClient);
        for (int i = 0; i < 5_000; i++) {
            writer.log(row());
        }

        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(5_000);
    }

    private static void waitForRows(int expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (rowsWritten() < expected && System.nanoTime() < deadline) {
            LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
        }
    }

    private static int rowsWritten() {
        return jdbcClient.sql("SELECT count(*) FROM request_log").query(Integer.class).single();
    }

    static RequestLogEntry row() {
        return new RequestLogEntry(
                UUID.randomUUID(), ANONYMOUS_KEY, "trace-" + UUID.randomUUID(), "smart", "openai", "gpt-5", null, null, false, "MISS", null,
                120, 34, new BigDecimal("0.000123"), BigDecimal.ZERO, 50, 120, 1, List.of("openai"), "OK", null, Instant.now());
    }
}
