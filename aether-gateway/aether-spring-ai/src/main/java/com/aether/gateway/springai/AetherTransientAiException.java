package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ProviderResponse;
import org.springframework.ai.retry.TransientAiException;

/**
 * A failure another identical call may not hit: every provider of the
 * route was unavailable, rate limited or timing out. The router has
 * already retried and failed over, so retry later, not at once.
 */
public final class AetherTransientAiException extends TransientAiException implements AetherFailure {

    private final transient ProviderResponse.ProviderError error;

    AetherTransientAiException(ProviderResponse.ProviderError error, Throwable cause) {
        super(Failures.describe(error), cause);
        this.error = error;
    }

    @Override
    public ProviderResponse.ProviderError error() {
        return error;
    }
}
