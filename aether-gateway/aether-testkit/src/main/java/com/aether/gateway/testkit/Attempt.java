package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.AttemptOutcome;

import java.time.Duration;
import java.util.Optional;

/**
 * One try at one provider within a call, as the router reported it.
 * {@code model} is the upstream model sent to that provider.
 * {@code errorType} is the provider error code, or {@code circuit_open},
 * {@code bulkhead_full}, {@code waiting_retry_after} or
 * {@code would_ignore_parameter} when the router did not call the provider
 * at all, in which case {@code interaction} is empty;
 * {@link #reachedAProvider()} tells the two apart. {@code retryAfter} is
 * the wait the provider asked for with its failure or, for
 * {@code waiting_retry_after}, what was left of the wait it had asked an
 * earlier call for.
 */
public record Attempt(int number, String provider, String model, Outcome outcome, Optional<String> errorType,
                      Optional<ProviderInteraction> interaction, Optional<Duration> retryAfter) {

    /** A try whose provider asked for no wait. */
    public Attempt(int number, String provider, String model, Outcome outcome, Optional<String> errorType,
                   Optional<ProviderInteraction> interaction) {
        this(number, provider, model, outcome, errorType, interaction, Optional.empty());
    }

    /** Whether a provider was called, which is what {@link GatewayCall#upstreamAttempts()} counts. */
    public boolean reachedAProvider() {
        return asReported().reachedAProvider();
    }

    /** Whether the provider is in the call's {@link GatewayCall#failoverChain()} because of this try. */
    boolean triedTheProvider() {
        return asReported().triedTheProvider();
    }

    private AttemptOutcome asReported() {
        return errorType.map(AttemptOutcome::failed).orElseGet(AttemptOutcome::served);
    }

    public enum Outcome {
        /** The provider answered and its answer was returned. */
        SERVED,
        /** The try failed and the router moved on: a retry of the same provider or the next one in the chain. */
        FAILED_OVER,
        /** The try failed and the call ended with it. */
        FAILED
    }
}
