package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.QuotaContract;
import com.aether.gateway.quota.inmemory.MutableClock;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteQuotaAdapterTest extends QuotaContract {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-30T23:50:00Z"));
    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteQuotaAdapter adapter = new SqliteQuotaAdapter(database, clock);

    @Override
    protected QuotaPort quota() {
        return adapter;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private void restart() {
        database.close();
        database = LiteSchema.open(dataDir);
        adapter = new SqliteQuotaAdapter(database, clock);
    }

    private static ApiKeyContext budgeted(String keyId) {
        return new ApiKeyContext(keyId, null, null, 1_000L);
    }

    @Test
    void budgetUsageSurvivesARestart() {
        adapter.checkAndReserve(budgeted("k"), "r1", 400);
        adapter.reconcile("k", "r1", 600);

        restart();

        assertThat(adapter.checkAndReserve(budgeted("k"), "r2", 401)).isEqualTo(new QuotaDecision.Rejected("budget_exceeded", 400));
        assertThat(adapter.checkAndReserve(budgeted("k"), "r3", 400)).isEqualTo(new QuotaDecision.Allowed("r3", 0, true));
    }

    @Test
    void aReservationMadeBeforeARestartIsReconciledAfterIt() {
        adapter.checkAndReserve(budgeted("k"), "r1", 800);

        restart();
        adapter.reconcile("k", "r1", 100);

        assertThat(adapter.checkAndReserve(budgeted("k"), "r2", 900)).isEqualTo(new QuotaDecision.Allowed("r2", 0, true));
    }

    @Test
    void reconcilingTheSameRequestTwiceChargesTheReservationOnlyOnce() {
        adapter.checkAndReserve(budgeted("k"), "r1", 500);
        adapter.reconcile("k", "r1", 100);

        adapter.reconcile("k", "r1", 100);

        assertThat(adapter.checkAndReserve(budgeted("k"), "r2", 801)).isEqualTo(new QuotaDecision.Rejected("budget_exceeded", 800));
    }

    @Test
    void anUnreconciledReservationIsForgottenAfterFiveMinutesButStaysCharged() {
        adapter.checkAndReserve(budgeted("k"), "r1", 300);

        clock.advance(Duration.ofMinutes(5));
        adapter.reconcile("k", "r1", 100);

        assertThat(adapter.checkAndReserve(budgeted("k"), "r2", 601)).isEqualTo(new QuotaDecision.Rejected("budget_exceeded", 600));
    }

    @Test
    void aReservationIsStillReconciledJustBeforeItExpires() {
        adapter.checkAndReserve(budgeted("k"), "r1", 300);
        clock.advance(Duration.ofMinutes(5).minusSeconds(1));

        adapter.reconcile("k", "r1", 100);

        assertThat(adapter.checkAndReserve(budgeted("k"), "r2", 900)).isEqualTo(new QuotaDecision.Allowed("r2", 0, true));
    }

    @Test
    void theBudgetStartsAfreshEachUtcMonth() {
        adapter.checkAndReserve(budgeted("k"), "r1", 1_000);

        clock.advance(Duration.ofMinutes(10));

        assertThat(adapter.checkAndReserve(budgeted("k"), "r2", 1_000)).isEqualTo(new QuotaDecision.Allowed("r2", 0, true));
    }

    @Test
    void anRpsRejectionReportsTheRemainingBudget() {
        var key = new ApiKeyContext("k", 1, null, 1_000L);
        adapter.checkAndReserve(key, "r1", 300);

        assertThat(adapter.checkAndReserve(key, "r2", 1)).isEqualTo(new QuotaDecision.Rejected("rps_exceeded", 700));
    }

    @Test
    void aConcurrencyRejectionReportsTheRemainingBudget() {
        var key = new ApiKeyContext("k", null, 1, 1_000L);
        adapter.checkAndReserve(key, "r1", 300);

        assertThat(adapter.checkAndReserve(key, "r2", 1)).isEqualTo(new QuotaDecision.Rejected("concurrency_exceeded", 700));
    }

    @Test
    void anUnbudgetedRejectionReportsNothingRemaining() {
        var key = new ApiKeyContext("k", 1, null, null);
        adapter.checkAndReserve(key, "r1", 300);

        assertThat(adapter.checkAndReserve(key, "r2", 1)).isEqualTo(new QuotaDecision.Rejected("rps_exceeded", 0));
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-lite-quota");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
