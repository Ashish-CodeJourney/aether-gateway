package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ProviderResponse;
import org.springframework.ai.retry.NonTransientAiException;

/** A failure the same call will hit again: the request was rejected, or no route matches its model. */
public final class AetherNonTransientAiException extends NonTransientAiException implements AetherFailure {

    private final transient ProviderResponse.ProviderError error;

    AetherNonTransientAiException(ProviderResponse.ProviderError error, Throwable cause) {
        super(Failures.describe(error), cause);
        this.error = error;
    }

    @Override
    public ProviderResponse.ProviderError error() {
        return error;
    }
}
