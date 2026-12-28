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
 *
 * @param spreadsWaits whether a wait the provider asked for is stretched a little, so that requests that
 *     were turned away together do not all come back in the same instant
 */
record Retries(RetryRules rules, Random random, boolean spreadsWaits) {

    private static final Duration LONGEST_STRETCH = Duration.ofSeconds(1);

    /**
     * Whether the provider may be asked again.
     *
     * @param failures how often the provider has failed this request so far
     * @param askedAgainAfterThisFailure false for a failure that is not retried on the same provider, such as a timeout
     * @param retryAfter the wait the provider asked for with this failure
     */
    boolean allowAnotherTry(int failures, boolean askedAgainAfterThisFailure, Optional<Duration> retryAfter, TimeoutBudget budget) {
        return failures <= rules.maxRetriesPerProvider() && askedAgainAfterThisFailure && !budget.isExhausted()
                && retryAfter.filter(asked -> asked.compareTo(rules.maxRetryAfterWait()) > 0).isEmpty();
    }

    /** The wait before the next try on the same provider, taken from {@code budget}; empty when the provider is not asked again. */
    Optional<Duration> waitBeforeAnotherTry(int failures, boolean askedAgainAfterThisFailure, Optional<Duration> retryAfter,
                                            TimeoutBudget budget) {
        if (!allowAnotherTry(failures, askedAgainAfterThisFailure, retryAfter, budget)) {
            return Optional.empty();
        }
        return spend(retryAfter.map(this::stretched).orElseGet(() -> Duration.ofMillis(rules.backoff().delayMillis(failures, random))), budget);
    }

    /** Takes a wait from the request's time; empty when it would leave none for the call after it. */
    static Optional<Duration> spend(Duration wait, TimeoutBudget budget) {
        if (wait.compareTo(budget.remaining()) >= 0) {
            return Optional.empty();
        }
        budget.spend(wait);
        return Optional.of(wait);
    }

    /** The wait the provider asked for and up to a tenth more, at most a second; never less. */
    Duration stretched(Duration asked) {
        if (!spreadsWaits) {
            return asked;
        }
        Duration tenth = asked.dividedBy(10);
        Duration longest = tenth.compareTo(LONGEST_STRETCH) < 0 ? tenth : LONGEST_STRETCH;
        return asked.plusNanos((long) (random.nextDouble() * longest.toNanos()));
    }
}
