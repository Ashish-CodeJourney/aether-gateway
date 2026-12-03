package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ProviderAttempt;

public interface ProviderAttemptObserver {

    ProviderAttemptObserver NOOP = attempt -> outcome -> {
    };

    InFlightAttempt started(ProviderAttempt attempt);

    interface InFlightAttempt {
        void ended(AttemptOutcome outcome);
    }
}
