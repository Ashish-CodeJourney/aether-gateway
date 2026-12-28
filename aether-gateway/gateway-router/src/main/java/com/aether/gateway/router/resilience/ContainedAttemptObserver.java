package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

/**
 * A caller's observer that can no longer do harm: what it throws is
 * logged instead of ending the request, which would also leave the
 * attempt it was told about unfinished.
 */
record ContainedAttemptObserver(ProviderAttemptObserver observer) implements ProviderAttemptObserver {

    private static final Log log = LogFactory.getLog(ProviderAttemptObserver.class);
    private static final InFlightAttempt UNWATCHED = outcome -> { };

    static ProviderAttemptObserver around(ProviderAttemptObserver observer) {
        return observer == NOOP ? observer : new ContainedAttemptObserver(observer);
    }

    @Override
    public InFlightAttempt started(ProviderAttempt attempt) {
        InFlightAttempt watched;
        try {
            watched = observer.started(attempt);
        } catch (RuntimeException failure) {
            logFailure(attempt, failure);
            return UNWATCHED;
        }
        return watched == null ? UNWATCHED : outcome -> {
            try {
                watched.ended(outcome);
            } catch (RuntimeException failure) {
                logFailure(attempt, failure);
            }
        };
    }

    private static void logFailure(ProviderAttempt attempt, RuntimeException failure) {
        log.warn("An attempt observer failed on attempt " + attempt.number() + " at provider '" + attempt.provider()
                + "'; the request is not affected", failure);
    }
}
