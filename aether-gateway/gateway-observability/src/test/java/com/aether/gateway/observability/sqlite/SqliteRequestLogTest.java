package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.observability.RequestLogContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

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
