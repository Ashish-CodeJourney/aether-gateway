package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.TimeoutBudget;

import java.time.Duration;
import java.util.Optional;
import java.util.Random;

/**
 * Whether a provider that has just failed is asked again, and after how
 * long a wait. A wait the provider asked for takes the place of the
 * computed one, unless it is longer than the rules allow: then the
 * provider is not asked again. The wait is part of the request's time:
 * it is taken from the request's budget, and a wait that would leave no
 * time for the retry is not made at all, so the request moves on to the
 * next provider while it still has time for one.
 */
record Retries(RetryRules rules, Random random) {

    /**
     * The wait before the next try on the same provider, taken from
     * {@code budget}; empty when the provider is not asked again.
     *
     * @param failures how often the provider has failed this request so far
     * @param askedAgainAfterThisFailure false for a failure that is not retried on the same provider, such as a timeout
     * @param retryAfter the wait the provider asked for with this failure
     */
    Optional<Duration> waitBeforeAnotherTry(int failures, boolean askedAgainAfterThisFailure, Optional<Duration> retryAfter,
                                            TimeoutBudget budget) {
        if (failures > rules.maxRetriesPerProvider() || !askedAgainAfterThisFailure || budget.isExhausted()) {
            return Optional.empty();
        }
        if (retryAfter.filter(asked -> asked.compareTo(rules.maxRetryAfterWait()) > 0).isPresent()) {
            return Optional.empty();
        }
        Duration wait = retryAfter.orElseGet(() -> Duration.ofMillis(rules.backoff().delayMillis(failures, random)));
        if (wait.compareTo(budget.remaining()) >= 0) {
            return Optional.empty();
        }
        budget.spend(wait);
        return Optional.of(wait);
    }
}
