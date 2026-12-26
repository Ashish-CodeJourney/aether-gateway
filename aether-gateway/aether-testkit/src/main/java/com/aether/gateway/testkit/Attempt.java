package com.aether.gateway.testkit;

import java.util.Optional;

/**
 * One try at one provider within a call, as the router reported it.
 * {@code model} is the upstream model sent to that provider.
 * {@code errorType} is the provider error code, or {@code circuit_open} /
 * {@code bulkhead_full} when the router did not call the provider at all,
 * in which case {@code interaction} is empty.
 */
public record Attempt(int number, String provider, String model, Outcome outcome, Optional<String> errorType,
                      Optional<ProviderInteraction> interaction) {

    public enum Outcome {
        /** The provider answered and its answer was returned. */
        SERVED,
        /** The try failed and the router moved on: a retry of the same provider or the next one in the chain. */
        FAILED_OVER,
        /** The try failed and the call ended with it. */
        FAILED
    }

    String describe() {
        String result = switch (outcome) {
            case SERVED -> "served";
            case FAILED_OVER -> "failed over";
            case FAILED -> "failed";
        };
        return provider + "/" + model + " -> " + result + errorType.map(type -> " (" + type + ")").orElse("");
    }
}
