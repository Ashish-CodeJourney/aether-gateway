package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.StreamAttribution;

/**
 * The number a chat completion reports as {@code X-Aether-Attempts} and
 * stores as {@code attempt_count}: tries on the provider that answered,
 * retries included. Clients and stored rows already hold that number, so
 * it stays what it is; every provider call made for a request is
 * {@code upstreamAttempts} on the same types.
 */
@SuppressWarnings("deprecation")
final class ReportedAttempts {

    private ReportedAttempts() {
    }

    static int of(ProviderResponse.Completion completion) {
        return completion.attemptCount();
    }

    static int of(ProviderResponse.ProviderError error) {
        return error.attemptCount();
    }

    static int of(StreamAttribution attribution) {
        return attribution.attemptCount();
    }
}
