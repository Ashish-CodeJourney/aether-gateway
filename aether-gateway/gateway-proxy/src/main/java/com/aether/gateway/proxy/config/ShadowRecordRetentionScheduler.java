package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.ShadowRecordPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;

/**
 * Issue #29: deletes shadow records older than {@code aether.shadow.retention-days}, at startup and daily, in every
 * mode, following {@link RequestLogPartitionScheduler}'s pattern. At least two days are kept so the current UTC day's
 * shadow budget is always summed from complete records.
 */
public class ShadowRecordRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(ShadowRecordRetentionScheduler.class);
    private static final long ONE_DAY_MS = 24L * 60 * 60 * 1000;

    private final ShadowRecordPort store;
    private final Duration retention;
    private final Clock clock;

    public ShadowRecordRetentionScheduler(ShadowRecordPort store, int retentionDays, Clock clock) {
        if (retentionDays < 2) {
            throw new IllegalArgumentException("aether.shadow.retention-days must be at least 2, was " + retentionDays);
        }
        this.store = store;
        this.retention = Duration.ofDays(retentionDays);
        this.clock = clock;
    }

    @Scheduled(initialDelay = 0, fixedRate = ONE_DAY_MS)
    public void purge() {
        try {
            int deleted = store.deleteOlderThan(clock.instant().minus(retention));
            if (deleted > 0) {
                log.info("Deleted {} shadow record(s) older than {} day(s)", deleted, retention.toDays());
            }
        } catch (RuntimeException e) {
            log.error("shadow_record retention failed; it will be retried on the next run", e);
        }
    }
}
