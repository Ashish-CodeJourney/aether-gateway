package com.aether.gateway.quota;

import com.aether.gateway.core.port.SpendHistoryPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class SpendHistoryContract {

    /** A history keeping {@code fineRetention} ten-second and {@code coarseRetention} coarse buckets per key. */
    protected abstract SpendHistoryPort history(long fineRetention, long coarseRetention);

    protected SpendHistoryPort history(long retentionBuckets) {
        return history(retentionBuckets, retentionBuckets);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    @Test
    void aKeyWithNoSpendSumsToZero() {
        assertThat(history(100).sum(key(), 0, 50)).isEqualByComparingTo("0");
    }

    @Test
    void spendInTheSameBucketAddsUp() {
        SpendHistoryPort history = history(100);
        String key = key();

        history.add(key, 10, new BigDecimal("0.25"));
        history.add(key, 10, new BigDecimal("0.50"));

        assertThat(history.sum(key, 10, 10)).isEqualByComparingTo("0.75");
    }

    @Test
    void aSumCoversOnlyBucketsInItsInclusiveRange() {
        SpendHistoryPort history = history(100);
        String key = key();
        history.add(key, 9, new BigDecimal("1"));
        history.add(key, 10, new BigDecimal("2"));
        history.add(key, 12, new BigDecimal("4"));
        history.add(key, 13, new BigDecimal("8"));

        assertThat(history.sum(key, 10, 12)).isEqualByComparingTo("6");
    }

    @Test
    void spendIsScopedToItsKey() {
        SpendHistoryPort history = history(100);
        String key = key();
        history.add(key, 10, new BigDecimal("3"));

        assertThat(history.sum(key(), 0, 100)).isEqualByComparingTo("0");
    }

    @Test
    void bucketsOlderThanTheRetentionAreDropped() {
        SpendHistoryPort history = history(5);
        String key = key();
        history.add(key, 1, new BigDecimal("1"));

        history.add(key, 20, new BigDecimal("2"));

        assertThat(history.sum(key, 0, 20)).isEqualByComparingTo("2");
    }

    @Test
    void historyIsSharedByEveryClientOfTheSameStore() {
        String key = key();
        history(100).add(key, 10, new BigDecimal("1.5"));

        assertThat(sharedPeer(100).sum(key, 0, 20)).isEqualByComparingTo("1.5");
    }

    /** A second client of the same backing store (another replica), or the same instance for in-memory. */
    protected abstract SpendHistoryPort sharedPeer(long retentionBuckets);


    @Test
    void everyFineBucketAlsoCountsTowardsItsCoarseBucket() {
        SpendHistoryPort history = history(100, 100);
        String key = key();
        long factor = SpendHistoryPort.COARSE_FACTOR;
        history.add(key, 0, new BigDecimal("1"));
        history.add(key, factor - 1, new BigDecimal("2"));
        history.add(key, factor, new BigDecimal("4"));
        history.add(key, 3 * factor, new BigDecimal("8"));

        assertThat(history.sumCoarse(key, 0, 0)).isEqualByComparingTo("3");
        assertThat(history.sumCoarse(key, 0, 2)).isEqualByComparingTo("7");
    }

    @Test
    void coarseBucketsAreKeptLongerThanFineOnes() {
        SpendHistoryPort history = history(5, 100);
        String key = key();
        long factor = SpendHistoryPort.COARSE_FACTOR;
        history.add(key, 1, new BigDecimal("1"));

        history.add(key, 10 * factor, new BigDecimal("2"));

        assertThat(history.sum(key, 0, 10 * factor)).isEqualByComparingTo("2");
        assertThat(history.sumCoarse(key, 0, 10)).isEqualByComparingTo("3");
    }

    @Test
    void coarseBucketsOlderThanTheirRetentionAreDropped() {
        SpendHistoryPort history = history(5, 3);
        String key = key();
        long factor = SpendHistoryPort.COARSE_FACTOR;
        history.add(key, 0, new BigDecimal("1"));

        history.add(key, 10 * factor, new BigDecimal("2"));

        assertThat(history.sumCoarse(key, 0, 10)).isEqualByComparingTo("2");
    }
}
