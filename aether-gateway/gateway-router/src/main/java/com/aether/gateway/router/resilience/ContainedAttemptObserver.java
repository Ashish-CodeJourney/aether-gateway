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
public record ContainedAttemptObserver(ProviderAttemptObserver observer) implements ProviderAttemptObserver {

    private static final Log log = LogFactory.getLog(ProviderAttemptObserver.class);
    private static final InFlightAttempt UNWATCHED = outcome -> { };

    /** By class, because applications pass a new lambda with every call, and it is the same code that fails. */
    private static final ClassValue<ObserverFailures> FAILURES = new ClassValue<>() {
        @Override
        protected ObserverFailures computeValue(Class<?> observer) {
            return new ObserverFailures(observer.getName(), log::warn, System::nanoTime);
        }
    };

    /** This observer, contained; one that already is, or that does nothing, is returned as it is. */
    public static ProviderAttemptObserver around(ProviderAttemptObserver observer) {
        return observer == NOOP || observer instanceof ContainedAttemptObserver ? observer : new ContainedAttemptObserver(observer);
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

    private void logFailure(ProviderAttempt attempt, RuntimeException failure) {
        FAILURES.get(observer.getClass()).failed(attempt, failure);
    }
}
