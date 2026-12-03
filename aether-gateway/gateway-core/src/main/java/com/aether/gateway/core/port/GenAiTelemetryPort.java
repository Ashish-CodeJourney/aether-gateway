package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.domain.ProviderAttempt;

public interface GenAiTelemetryPort {

    GenAiTelemetryPort NOOP = operation -> {
    };

    void record(GenAiOperation operation);

    default GenAiSpan start(String operationName, String requestModel) {
        return this::record;
    }

    interface GenAiSpan extends ProviderAttemptObserver {

        void end(GenAiOperation operation);

        @Override
        default InFlightAttempt started(ProviderAttempt attempt) {
            return ProviderAttemptObserver.NOOP.started(attempt);
        }
    }
}
