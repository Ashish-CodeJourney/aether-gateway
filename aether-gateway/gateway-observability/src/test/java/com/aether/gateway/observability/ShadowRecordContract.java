package com.aether.gateway.observability;

import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;
import com.aether.gateway.core.port.ShadowRecordPort;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #29: what every shadow record store promises, in lite (SQLite), full (Postgres) and in-memory form. */
public abstract class ShadowRecordContract {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00.123Z");
    private static final RecursiveComparisonConfiguration MONEY_BY_VALUE = RecursiveComparisonConfiguration.builder()
            .withComparatorForType(Comparator.<BigDecimal>naturalOrder(), BigDecimal.class)
            .build();

    protected abstract ShadowRecordPort store();

    private static ShadowRecord record(String route, String status, int latencyMs, String costUsd, Integer judgeScore,
                                       String judgeCostUsd, Instant at) {
        return new ShadowRecord(UUID.randomUUID(), route, "chat-v2", UUID.randomUUID().toString(), status,
                "OK".equals(status) ? null : "provider_error", 120, latencyMs, 10, 20, new BigDecimal(costUsd),
                "primary answer", "OK".equals(status) ? "candidate answer" : null, judgeScore, new BigDecimal(judgeCostUsd), at);
    }

    @Test
    void aSavedRecordIsReadBackWhole() {
        ShadowRecord saved = record("chat", "OK", 90, "0.0042", 7, "0.0001", T0);

        store().save(saved);

        assertThat(store().recent("chat", 10))
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(saved);
    }

    @Test
    void aRecordWithoutKeyOutputOrJudgeRoundTrips() {
        ShadowRecord saved = new ShadowRecord(UUID.randomUUID(), "chat", "chat-v2", null, "ERROR", "timeout",
                50, 3000, 0, 0, BigDecimal.ZERO, null, null, null, BigDecimal.ZERO, T0);

        store().save(saved);

        assertThat(store().recent("chat", 10))
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(saved);
    }

    @Test
    void recentIsNewestFirstForOneRouteUpToTheLimit() {
        ShadowRecord first = record("chat", "OK", 1, "0", null, "0", T0);
        ShadowRecord second = record("chat", "OK", 2, "0", null, "0", T0.plusSeconds(1));
        ShadowRecord third = record("chat", "OK", 3, "0", null, "0", T0.plusSeconds(2));
        store().save(first);
        store().save(second);
        store().save(third);
        store().save(record("other", "OK", 4, "0", null, "0", T0.plusSeconds(3)));

        assertThat(store().recent("chat", 2)).extracting(ShadowRecord::id).containsExactly(third.id(), second.id());
    }

    @Test
    void spendSinceAnInstantAddsCandidateAndJudgeCostForOneRoute() {
        store().save(record("chat", "OK", 1, "0.010", 5, "0.001", T0.minusSeconds(60)));
        store().save(record("chat", "OK", 1, "0.020", 5, "0.002", T0));
        store().save(record("chat", "ERROR", 1, "0.003", null, "0", T0.plusSeconds(5)));
        store().save(record("other", "OK", 1, "1.000", null, "0", T0));

        assertThat(store().spentSince("chat", T0)).isEqualByComparingTo("0.025");
        assertThat(store().spentSince("nothing", T0)).isEqualByComparingTo("0");
    }

    @Test
    void statsTotalEachShadowedRouteAndItsCandidate() {
        store().save(record("chat", "OK", 100, "0.010", 8, "0.001", T0));
        store().save(record("chat", "OK", 300, "0.020", 6, "0.001", T0));
        store().save(record("chat", "ERROR", 50, "0", null, "0", T0));

        assertThat(store().shadowStats())
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(new ShadowStats("chat", "chat-v2", 3, 1, 450, 360, new BigDecimal("0.032"), 2, 14));
    }

    @Test
    void retentionDeletesRecordsOlderThanTheCutoffAndKeepsTheRest() {
        ShadowRecord old = record("chat", "OK", 1, "0.5", null, "0", T0.minusSeconds(3600));
        ShadowRecord kept = record("chat", "OK", 2, "0.1", null, "0", T0);
        store().save(old);
        store().save(kept);

        int deleted = store().deleteOlderThan(T0);

        assertThat(deleted).isEqualTo(1);
        assertThat(store().recent("chat", 10)).extracting(ShadowRecord::id).containsExactly(kept.id());
    }

    @Test
    void anEmptyStoreHasNoStats() {
        assertThat(store().shadowStats()).isEmpty();
        assertThat(store().recent("chat", 10)).isEmpty();
    }
}
