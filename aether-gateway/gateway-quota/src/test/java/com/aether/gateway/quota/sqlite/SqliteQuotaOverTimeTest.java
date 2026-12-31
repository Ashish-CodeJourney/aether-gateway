package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.QuotaOverTimeContract;
import com.aether.gateway.quota.inmemory.MutableClock;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class SqliteQuotaOverTimeTest extends QuotaOverTimeContract {

    @TempDir
    private Path dataDir;

    private final MutableClock clock = new MutableClock(START);
    private SqliteDatabase database;
    private SqliteQuotaAdapter adapter;

    @Override
    protected QuotaPort quota() {
        if (adapter == null) {
            database = LiteSchema.open(dataDir);
            adapter = new SqliteQuotaAdapter(database, clock);
        }
        return adapter;
    }

    @Override
    protected void pass(Duration time) {
        clock.advance(time);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void aRestartFreesEverySlotAndForgetsNoTokens() {
        quota().checkAndReserve(new ApiKeyContext(keyId, null, 1, 1_000L), "crashed", 300);

        database.close();
        adapter = null;

        assertThat(quota().checkAndReserve(new ApiKeyContext(keyId, null, 1, 1_000L), "next", 700))
                .isEqualTo(new QuotaDecision.Allowed("next", 0, true));
    }

    /** Without a budget nothing is written to the database until the request is settled. */
    @Test
    void admittingARequestCostsNoMoreWithTenThousandInFlight() {
        var unlimited = new ApiKeyContext(keyId, null, null, null);
        QuotaPort quota = quota();

        assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                IntStream.range(0, 20_000).forEach(i -> quota.checkAndReserve(unlimited, "running-" + i, 1)));
    }
}
