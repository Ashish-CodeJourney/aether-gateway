package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ProviderResponse;

import java.util.List;

/**
 * What both exceptions of this module carry: the gateway's own error,
 * with its code, status and the providers that were tried. Catch
 * {@code TransientAiException} or {@code NonTransientAiException} as with
 * any Spring AI model, and read the details through this interface.
 */
public interface AetherFailure {

    ProviderResponse.ProviderError error();

    /** The gateway's error code, for example {@code no_healthy_provider}, {@code provider_error} or {@code unknown_route}. */
    default String errorCode() {
        return error().errorCode();
    }

    /** The HTTP status the gateway server would answer this failure with. */
    default int httpStatus() {
        return error().httpStatus();
    }

    /** Every provider tried, in order; empty when the failure happened before any was. */
    default List<String> failoverChain() {
        return error().failoverChain();
    }
}
