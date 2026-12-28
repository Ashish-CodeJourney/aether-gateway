package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ProviderResponse;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * What the providers one request tried said about when to come back, to
 * tell the caller when none of them could serve it. Only the last thing
 * each provider said counts. The caller is told to wait only when the
 * request ended on a provider that was rate limited or unavailable;
 * after any other failure, waiting is not what would help.
 */
final class WaitsAskedFor {

    private static final Set<Integer> COME_BACK_LATER = Set.of(429, 503, 529);

    private final LongSupplier nanoClock;
    private final Map<ChainMember, Long> readyAtNanos = new HashMap<>();
    private boolean endedOnComeBackLater;

    WaitsAskedFor(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    void failed(ChainMember member, ProviderResponse.ProviderError error) {
        endedOnComeBackLater = COME_BACK_LATER.contains(error.httpStatus());
        error.retryAfter().ifPresentOrElse(
                wait -> readyAtNanos.put(member, nanoClock.getAsLong() + wait.toNanos()),
                () -> readyAtNanos.remove(member));
    }

    void leftAlone(ChainMember member, Duration timeLeft) {
        endedOnComeBackLater = true;
        readyAtNanos.put(member, nanoClock.getAsLong() + timeLeft.toNanos());
    }

    /** The time until the first of the providers may be called again; empty when none said, or when waiting would not help. */
    Optional<Duration> shortest() {
        if (!endedOnComeBackLater) {
            return Optional.empty();
        }
        long now = nanoClock.getAsLong();
        return readyAtNanos.values().stream()
                .map(readyAt -> Duration.ofNanos(Math.max(1, readyAt - now)))
                .min(Duration::compareTo);
    }
}
