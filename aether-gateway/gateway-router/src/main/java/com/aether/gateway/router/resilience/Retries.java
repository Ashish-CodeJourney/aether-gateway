package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.TimeoutBudget;

import java.time.Duration;
import java.util.Optional;
import java.util.Random;

/**
 * Whether a provider that has just failed is asked again, and after how
 * long a wait. The wait is part of the request's time: it is taken from
 * the request's budget, and a wait that would leave no time for the
 * retry is not made at all, so the request moves on to the next provider
 * while it still has time for one.
 */
record Retries(RetryBackoff backoff, int perProvider, Random random) {

    /**
     * The wait before the next try on the same provider, taken from
     * {@code budget}; empty when the provider is not asked again.
     *
     * @param failures how often the provider has failed this request so far
     * @param askedAgainAfterThisFailure false for a failure that is not retried on the same provider, such as a timeout
     */
    Optional<Duration> waitBeforeAnotherTry(int failures, boolean askedAgainAfterThisFailure, TimeoutBudget budget) {
        if (failures > perProvider || !askedAgainAfterThisFailure || budget.isExhausted()) {
            return Optional.empty();
        }
        Duration wait = Duration.ofMillis(backoff.delayMillis(failures, random));
        if (wait.compareTo(budget.remaining()) >= 0) {
            return Optional.empty();
        }
        budget.spend(wait);
        return Optional.of(wait);
    }
}
