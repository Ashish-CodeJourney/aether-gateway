package com.example.support;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Logs every attempt that did not produce the answer, so a failover can be followed in the log. It keeps nothing. */
final class AttemptLog implements ProviderAttemptObserver {

    private static final Logger log = LoggerFactory.getLogger(AttemptLog.class);

    @Override
    public InFlightAttempt started(ProviderAttempt attempt) {
        return outcome -> {
            if (!AttemptOutcome.served().equals(outcome)) {
                log.warn("Attempt {} on {}/{} {}: {}",
                        attempt.number(), attempt.provider(), attempt.model(), outcome.outcome(), outcome.errorType().orElse("unknown"));
            }
        };
    }
}
