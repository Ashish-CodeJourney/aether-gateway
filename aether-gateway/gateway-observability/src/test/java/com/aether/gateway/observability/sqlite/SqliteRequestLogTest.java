package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.observability.QueuedRequestLog;
import com.aether.gateway.observability.RequestLogContract;
import com.aether.gateway.observability.RequestLogQueueSettings;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqliteRequestLogTest extends RequestLogContract {

    @Override
    protected RequestLogStore emptyStore() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 10_000);
        return new RequestLogStore(log, log, log, log, log, log);
    }

    @Override
    protected UUID registeredApiKeyId() {
        return UUID.randomUUID();
    }

    private static RequestLogEntry entryAt(Instant createdAt) {
        return new RequestLogEntry(
                UUID.randomUUID(), UUID.randomUUID(), "trace-1", "r", "p", "m", UUID.randomUUID(), 3, true, "EXACT_HIT", 0.97,
                1, 2, new BigDecimal("0.000123456789"), new BigDecimal("1.5"), 4, 5, 2, List.of("openai", "gemini"),
                "OK", "none", createdAt);
    }

    @Test
    void entriesSurviveARestartWithEveryFieldIntact() {
        Path dataDir = tempDir();
        RequestLogEntry entry = entryAt(Instant.parse("2026-11-01T00:00:00.123456789Z"));
        try (SqliteDatabase database = LiteSchema.open(dataDir)) {
            new SqliteRequestLog(database, 10).log(entry);
        }

        try (SqliteDatabase database = LiteSchema.open(dataDir)) {
            assertThat(new SqliteRequestLog(database, 10).recent(10)).containsExactly(entry);
        }
    }

    @Test
    void onceFullTheOldestEntriesAreDropped() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 3);
        Instant start = Instant.parse("2026-11-01T00:00:00Z");
        List<RequestLogEntry> entries = IntStream.range(0, 5).mapToObj(i -> entryAt(start.plusSeconds(i))).toList();

        entries.forEach(log::log);

        assertThat(log.recent(10)).containsExactly(entries.get(4), entries.get(3), entries.get(2));
        assertThat(log.query(start, start.plusSeconds(60), "model"))
                .singleElement()
                .satisfies(usage -> assertThat(usage.requestCount()).isEqualTo(3));
    }

    @Test
    void aBatchIsWrittenWholeAndPrunedOnce() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 3);
        Instant start = Instant.parse("2026-11-01T00:00:00Z");
        List<RequestLogEntry> entries = IntStream.range(0, 5).mapToObj(i -> entryAt(start.plusSeconds(i))).toList();

        log.write(entries);

        assertThat(log.recent(10)).containsExactly(entries.get(4), entries.get(3), entries.get(2));
    }

    @Test
    void aBatchWithARowSqliteRefusesIsNotWrittenAtAll() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 10);
        RequestLogEntry good = entryAt(Instant.parse("2026-11-01T00:00:00Z"));

        assertThatThrownBy(() -> log.write(List.of(good, withoutATime(good))))
                .satisfies(failure -> assertThat(log.isUnavailable(failure)).isFalse());

        assertThat(log.recent(10)).isEmpty();
    }

    /** A second process that has the file, a backup for example. */
    @Test
    void aFileThatIsLockedIsUnavailable() throws Exception {
        Path dataDir = tempDir();
        var log = new SqliteRequestLog(LiteSchema.open(dataDir), 10);
        try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve(SqliteDatabase.FILE_NAME));
                Statement statement = other.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");

            assertThatThrownBy(() -> log.write(List.of(entryAt(Instant.now()))))
                    .satisfies(failure -> assertThat(log.isUnavailable(failure)).isTrue());
        }
    }

    @Test
    void behindAQueueEveryRowOfABurstIsKept() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 100_000);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        var queue = new QueuedRequestLog(log, RequestLogQueueSettings.DEFAULTS, registry);

        IntStream.range(0, 30_000).forEach(i -> queue.log(entryAt(Instant.now())));
        queue.close();

        assertThat(log.recent(100_000)).hasSize(30_000);
        assertThat(registry.get("aether_gateway_request_log_dropped_total").counters()).allSatisfy(reason -> assertThat(reason.count()).isZero());
    }

    /** Postgres refuses the character, so neither store keeps it: a client could otherwise name a tool so that its request is not logged. */
    @Test
    void aNulInWhatAClientNamedIsLeftOut() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 10);
        RequestLogEntry logged = new RequestLogEntry(
                UUID.randomUUID(), UUID.randomUUID(), "t\u0000", "r\u0000", "p", "\u0000m\u0000", null, null, false, "MISS", null,
                1, 1, BigDecimal.ONE, BigDecimal.ZERO, 1, 1, 1, List.of("p\u0000"), "FAILED", "e\u0000", Instant.parse("2026-11-01T00:00:00Z"),
                "s\u0000", List.of("dr\u0000op", "\u0000", "fetch"), null, null, null, "c\u0000", "f\u0000");

        log.log(logged);

        RequestLogEntry kept = log.recent(1).getFirst();
        assertThat(kept.toString()).doesNotContain("\u0000");
        assertThat(kept.model()).isEqualTo("m");
        assertThat(kept.sessionId()).isEqualTo("s");
        assertThat(kept.toolCalls()).containsExactly("drop", "", "fetch");
    }

    private static RequestLogEntry withoutATime(RequestLogEntry e) {
        return new RequestLogEntry(e.id(), e.apiKeyId(), e.traceId(), e.routeAlias(), e.provider(), e.model(), e.promptId(), e.promptVersion(),
                e.streamed(), e.cacheOutcome(), e.similarity(), e.inputTokens(), e.outputTokens(), e.costUsd(), e.savedUsd(), e.ttfbMs(),
                e.totalMs(), e.attemptCount(), e.failoverChain(), e.status(), e.errorCode(), null);
    }

    @Test
    void costsAreSummedWithoutLosingPrecision() {
        var log = new SqliteRequestLog(LiteSchema.open(tempDir()), 10);
        Instant at = Instant.parse("2026-11-01T00:00:00Z");
        log.log(entryAt(at));
        log.log(entryAt(at.plusSeconds(1)));

        assertThat(log.query(at, at.plusSeconds(2), "model").getFirst().costUsd()).isEqualByComparingTo("0.000246913578");
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-lite-log");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
