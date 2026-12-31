package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
    /** Not through the writer's pool, which takes a moment to recover when the database was away. */
    private static JdbcClient observer;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @BeforeAll
    static void startPostgres() {
        postgres = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
        postgres.start();
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(postgres.getJdbcUrl());
        dataSource.setUsername(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        dataSource.setConnectionTimeout(1_000);
        Path migrations = Path.of("../../db/migrations").toAbsolutePath().normalize();
        Flyway.configure().dataSource(dataSource).locations("filesystem:" + migrations).load().migrate();
        jdbcClient = JdbcClient.create(dataSource);
        observer = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    @AfterAll
    static void stopPostgres() {
        dataSource.close();
        postgres.stop();
    }

    @BeforeEach
    void emptyTable() {
        observer.sql("TRUNCATE request_log").update();
    }

    @Test
    void everyRowOfALoadFasterThanOneInsertPerRowIsWritten() {
        JdbcRequestLogWriter writer = writer();
        int rows = 40_000;
        long start = System.nanoTime();
        for (int i = 0; i < rows; i++) {
            LockSupport.parkNanos(start + i * 1_000_000_000L / ROWS_PER_SECOND - System.nanoTime());
            writer.log(row());
        }
        waitForRows(rows);
        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(rows);
        assertThat(dropped()).isZero();
        assertThat(registry.get("aether_gateway_request_log_written_total").counter().count()).isEqualTo(rows);
    }

    @Test
    void whatIsQueuedWhenTheWriterStopsIsWritten() {
        JdbcRequestLogWriter writer = writer();
        for (int i = 0; i < 5_000; i++) {
            writer.log(row());
        }

        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(5_000);
    }

    @Test
    void rowsLoggedWhileTheDatabaseIsAwayAreWrittenOnceItIsBack() throws InterruptedException {
        // One by one, so that a failure taken for a row's own would drop that row at once.
        JdbcRequestLogWriter writer = new JdbcRequestLogWriter(
                jdbcClient, new RequestLogQueueSettings(50_000, 1, Duration.ZERO, Duration.ofSeconds(5)), registry);
        writer.log(row());
        waitForRows(1);
        // From another database: connections of this one are what is taken away.
        JdbcClient elsewhere = JdbcClient.create(new DriverManagerDataSource(
                postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/postgres"), postgres.getUsername(), postgres.getPassword()));
        elsewhere.sql("ALTER DATABASE " + postgres.getDatabaseName() + " ALLOW_CONNECTIONS false").update();
        try {
            elsewhere.sql("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = :name")
                    .param("name", postgres.getDatabaseName()).query().listOfRows();
            for (int i = 0; i < 2_000; i++) {
                writer.log(row());
            }
            Thread.sleep(3_000);
        } finally {
            elsewhere.sql("ALTER DATABASE " + postgres.getDatabaseName() + " ALLOW_CONNECTIONS true").update();
        }
        waitForRows(2_001);
        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(2_001);
        assertThat(dropped()).isZero();
    }

    @Test
    void rowsLoggedWhileTheDatabaseAnswersThatItCannotWriteAreKept() throws InterruptedException {
        observer.sql("""
                CREATE FUNCTION disk_full() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION 'no space left on device' USING ERRCODE = '53100'; END $$""").update();
        observer.sql("CREATE TRIGGER disk_full BEFORE INSERT ON request_log FOR EACH STATEMENT EXECUTE FUNCTION disk_full()").update();
        JdbcRequestLogWriter writer = writer();
        try {
            for (int i = 0; i < 20; i++) {
                writer.log(row());
            }
            Thread.sleep(1_000);
        } finally {
            observer.sql("DROP FUNCTION disk_full() CASCADE").update();
        }
        waitForRows(20);
        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(20);
        assertThat(dropped()).isZero();
    }

    @Test
    void aRowPostgresRefusesDoesNotTakeItsBatchWithIt() {
        JdbcRequestLogWriter writer = writer();
        for (int i = 0; i < 400; i++) {
            writer.log(i % 100 == 7 ? row(UUID.randomUUID()) : row());
        }
        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(396);
        assertThat(registry.get("aether_gateway_request_log_dropped_total").tag("reason", "write_failed").counter().count()).isEqualTo(4);
    }

    /** Postgres refuses the character, so neither store keeps it: a client could otherwise name a tool so that its request is not logged. */
    @Test
    void aNulInWhatAClientNamedIsLeftOut() {
        JdbcRequestLogWriter writer = writer();
        RequestLogEntry logged = new RequestLogEntry(
                UUID.randomUUID(), ANONYMOUS_KEY, "t\u0000", "r\u0000", "p", "\u0000m\u0000", null, null, false, "MISS", null,
                1, 1, BigDecimal.ONE, BigDecimal.ZERO, 1, 1, 1, List.of("p\u0000"), "FAILED", "e\u0000", Instant.now(),
                "s\u0000", List.of("dr\u0000op", "\u0000", "fetch"), null, null, null, "c\u0000", "f\u0000");

        writer.log(logged);
        writer.shutdown();

        assertThat(dropped()).isZero();
        assertThat(observer.sql("""
                SELECT concat_ws('|', trace_id, route_alias, model, error_code, session_id, customer_id, feature_id,
                    array_to_string(failover_chain, ','), array_to_string(tool_calls, ',')) FROM request_log""").query(String.class).single())
                .isEqualTo("t|r|m|e|s|c|f|p|drop,,fetch");
    }

    /** As after a commit whose answer was lost: the same rows come again. */
    @Test
    void aRowThatIsThereAlreadyIsNotAFailure() {
        JdbcRequestLogWriter writer = writer();
        RequestLogEntry row = row();
        writer.log(row);
        waitForRows(1);
        writer.log(row);
        writer.log(row());
        writer.shutdown();

        assertThat(rowsWritten()).isEqualTo(2);
        assertThat(dropped()).isZero();
    }

    private JdbcRequestLogWriter writer() {
        return new JdbcRequestLogWriter(jdbcClient, RequestLogQueueSettings.DEFAULTS, registry);
    }

    private double dropped() {
        return registry.get("aether_gateway_request_log_dropped_total").counters().stream().mapToDouble(Counter::count).sum();
    }

    private static void waitForRows(int expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (rowsWritten() < expected && System.nanoTime() < deadline) {
            LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
        }
    }

    private static int rowsWritten() {
        return observer.sql("SELECT count(*) FROM request_log").query(Integer.class).single();
    }

    private static RequestLogEntry row() {
        return row(ANONYMOUS_KEY);
    }

    private static RequestLogEntry row(UUID apiKeyId) {
        return new RequestLogEntry(
                UUID.randomUUID(), apiKeyId, "trace-" + UUID.randomUUID(), "smart", "openai", "gpt-5", null, null, false, "MISS", null,
                120, 34, new BigDecimal("0.000123"), BigDecimal.ZERO, 50, 120, 1, List.of("openai"), "OK", null, Instant.now());
    }
}
