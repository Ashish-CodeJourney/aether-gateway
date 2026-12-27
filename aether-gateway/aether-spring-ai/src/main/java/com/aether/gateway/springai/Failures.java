package com.aether.gateway.springai;

import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;

/**
 * The gateway reports a failed call as data. Spring AI callers expect an
 * exception whose type says whether trying again can help.
 */
final class Failures {

    private Failures() {
    }

    static RuntimeException from(ProviderResponse.ProviderError error) {
        return from(error, null);
    }

    static RuntimeException from(ProviderResponse.ProviderError error, Throwable cause) {
        return isTransient(error) ? new AetherTransientAiException(error, cause) : new AetherNonTransientAiException(error, cause);
    }

    static String describe(ProviderResponse.ProviderError error) {
        return error.errorCode() + " (HTTP " + error.httpStatus() + "): " + error.message();
    }

    private static boolean isTransient(ProviderResponse.ProviderError error) {
        boolean rejectedRequest = error.httpStatus() >= 400 && error.httpStatus() < 500;
        return error.retryable() || FailureClassifier.isRetryable(error.httpStatus()) || !rejectedRequest;
    }
}
