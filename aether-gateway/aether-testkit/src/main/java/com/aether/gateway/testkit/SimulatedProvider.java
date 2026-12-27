package com.aether.gateway.testkit;

/**
 * Implemented by a provider adapter that can answer from inside the test
 * process. The gateway's log marks its exchanges as simulated while
 * {@link #simulated()} is true, so
 * {@code assertThatAether(gateway).madeNoExternalProviderCalls()} accepts
 * them as it accepts a {@link MockLlm}'s. A cassette-backed provider is
 * simulated in replay and not while it records.
 */
public interface SimulatedProvider {

    /** True when this adapter answers without calling a provider. */
    boolean simulated();
}
