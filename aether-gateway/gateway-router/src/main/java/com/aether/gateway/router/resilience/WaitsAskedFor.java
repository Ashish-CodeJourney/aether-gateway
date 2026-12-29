package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * What the providers one request tried said about when to come back, to
 * tell the caller when none of them could serve it. Only the last thing
 * each provider said counts, and the order they were tried in does not
 * matter.
 *
 * <p>The caller is told to wait only when every provider that failed in
 * a way that may pass said for how long. One that did not, because it
 * answered a plain server error, timed out or lost the connection, may
 * work again at any moment, and to tell the caller to wait would be
 * wrong. A provider that was not called (open circuit, full bulkhead, no
 * credentials) or that refused the key says nothing about the time.
 */
final class WaitsAskedFor {

    private final LongSupplier nanoClock;
    private final Map<ChainMember, Optional<Long>> readyAtNanos = new HashMap<>();

    WaitsAskedFor(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /** A provider failed in a way another one, or a later call, may not. */
    void failed(ChainMember member, ProviderResponse.ProviderError error) {
        if (UpstreamFailure.AUTH_FAILED.equals(error.errorCode())) {
            return;
        }
        readyAtNanos.put(member, error.retryAfter().map(this::fromNow));
    }

    /** A provider had asked an earlier request to wait, and {@code timeLeft} of that is left. */
    void leftAlone(ChainMember member, Duration timeLeft) {
        readyAtNanos.put(member, Optional.of(fromNow(timeLeft)));
    }

    private long fromNow(Duration wait) {
        return nanoClock.getAsLong() + wait.toNanos();
    }

    /** The time until the first of the providers may be called again; empty when none said, or when one may work again at any moment. */
    Optional<Duration> shortest() {
        if (readyAtNanos.values().stream().anyMatch(Optional::isEmpty)) {
            return Optional.empty();
        }
        long now = nanoClock.getAsLong();
        return readyAtNanos.values().stream()
                .flatMap(Optional::stream)
                .map(readyAt -> Duration.ofNanos(Math.max(1, readyAt - now)))
                .min(Duration::compareTo);
    }
}
