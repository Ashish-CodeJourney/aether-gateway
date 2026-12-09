package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.ShadowRecordPort;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShadowRecordRetentionSchedulerTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneOffset.UTC);

    @Test
    void deletesShadowRecordsOlderThanTheRetentionWindow() {
        ShadowRecordPort store = mock(ShadowRecordPort.class);

        new ShadowRecordRetentionScheduler(store, 30, CLOCK).purge();

        verify(store).deleteOlderThan(Instant.parse("2026-11-09T03:00:00Z"));
    }

    @Test
    void aFailingPurgeIsSwallowedSoTheNextRunCanRetry() {
        ShadowRecordPort store = mock(ShadowRecordPort.class);
        when(store.deleteOlderThan(any())).thenThrow(new IllegalStateException("db down"));

        new ShadowRecordRetentionScheduler(store, 30, CLOCK).purge();

        assertThat(store).isNotNull();
    }

    @Test
    void retentionMustCoverAtLeastTheCurrentBudgetDay() {
        assertThatThrownBy(() -> new ShadowRecordRetentionScheduler(mock(ShadowRecordPort.class), 1, CLOCK))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
