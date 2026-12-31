package com.aether.gateway.proxy.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;

import java.time.Duration;

/**
 * How long the concurrency slot and the customer-budget hold of a request
 * outlive a gateway that died with the request in flight. A running
 * gateway renews them well before that.
 */
final class QuotaLease {

    private static final Duration SHORTEST = Duration.ofSeconds(10);
    private static final Duration LONGEST = Duration.ofHours(1);
    private static final int RENEWALS = 4;

    private final Duration duration;

    QuotaLease(@Value("${aether.quota.lease:5m}") String lease) {
        this.duration = DurationStyle.detectAndParse(lease);
        if (duration.compareTo(SHORTEST) < 0 || duration.compareTo(LONGEST) > 0) {
            throw new IllegalArgumentException("aether.quota.lease must be from 10s to 1h, was " + duration);
        }
    }

    Duration duration() {
        return duration;
    }

    /** Often enough that two renewals in a row can fail before anything is lost. */
    Duration renewal() {
        return duration.dividedBy(RENEWALS);
    }
}
