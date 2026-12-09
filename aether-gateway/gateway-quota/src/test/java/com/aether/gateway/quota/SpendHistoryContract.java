package com.aether.gateway.quota;

import com.aether.gateway.core.port.SpendHistoryPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class SpendHistoryContract {

    /** A history keeping {@code retentionBuckets} buckets per key. */
    protected abstract SpendHistoryPort history(long retentionBuckets);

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
}
