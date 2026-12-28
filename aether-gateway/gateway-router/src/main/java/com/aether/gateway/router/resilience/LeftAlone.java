package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.port.ProviderAdapter;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * The providers that asked not to be called for a while, kept by
 * provider and model as circuit breakers are. Until that time has passed
 * other requests pass such a provider over, as they do one whose circuit
 * is open, instead of finding out one by one that it still refuses. It is
 * not a circuit breaker: one answer is enough, the provider says for how
 * long, and nothing is measured or probed.
 *
 * <p>A caller that brings its own key to a provider has that key's
 * limits, not the gateway's: what a provider says to one is not held
 * against the other.
 */
final class LeftAlone {

    private final LongSupplier nanoClock;
    private final Duration atMost;
    private final ConcurrentMap<String, Long> untilNanos = new ConcurrentHashMap<>();

    LeftAlone(LongSupplier nanoClock, Duration atMost) {
        this.nanoClock = nanoClock;
        this.atMost = atMost;
    }

    void askedToWait(ChainMember member, ProviderAdapter adapter, String apiKeyId, Optional<Duration> retryAfter) {
        if (retryAfter.isEmpty() || atMost.isZero() || adapter.usesKeyOfCaller(apiKeyId)) {
            return;
        }
        Duration wait = retryAfter.get().compareTo(atMost) < 0 ? retryAfter.get() : atMost;
        long until = nanoClock.getAsLong() + wait.toNanos();
        untilNanos.merge(keyOf(member), until, (known, asked) -> asked - known > 0 ? asked : known);
    }

    /** How much longer the provider is to be left alone by this caller; empty when it may be called. */
    Optional<Duration> timeLeft(ChainMember member, ProviderAdapter adapter, String apiKeyId) {
        Long until = untilNanos.get(keyOf(member));
        if (until == null) {
            return Optional.empty();
        }
        long left = until - nanoClock.getAsLong();
        if (left <= 0) {
            untilNanos.remove(keyOf(member), until);
            return Optional.empty();
        }
        return adapter.usesKeyOfCaller(apiKeyId) ? Optional.empty() : Optional.of(Duration.ofNanos(left));
    }

    private static String keyOf(ChainMember member) {
        return member.provider() + ":" + member.model();
    }
}
