package com.example.support;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Watches one routed call. The router reports every provider it tries with
 * the model it sent there, which is the only place the model of the serving
 * chain member is available, and the price list is keyed by it.
 */
final class AttemptLog implements ProviderAttemptObserver {

    private static final Logger log = LoggerFactory.getLogger(AttemptLog.class);

    private final AtomicReference<ProviderAttempt> served = new AtomicReference<>();

    @Override
    public InFlightAttempt started(ProviderAttempt attempt) {
        return outcome -> {
            if (AttemptOutcome.served().equals(outcome)) {
                served.set(attempt);
                return;
            }
            log.warn("Attempt {} on {}/{} {}: {}",
                    attempt.number(), attempt.provider(), attempt.model(), outcome.outcome(), outcome.errorType().orElse("unknown"));
        };
    }

    Optional<ProviderAttempt> served() {
        return Optional.ofNullable(served.get());
    }
}
