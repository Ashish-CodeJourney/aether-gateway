package com.aether.gateway.springai;

import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.SessionRejection;

import java.util.Set;

/**
 * The gateway reports a failed call as data. Spring AI callers expect an
 * exception whose type says whether trying again can help.
 */
final class Failures {

    /**
     * A spent budget, a session or run that reached its limit, a detected
     * tool loop. The two budget codes without a constant are the reasons
     * of a quota rejection (QuotaDecision.Rejected) and of the per-customer
     * budget. Not here, because they pass by themselves: rps_exceeded,
     * concurrency_exceeded and an unavailable quota or session store.
     */
    private static final Set<String> DENIALS_A_RETRY_CANNOT_LIFT = Set.of(
            "budget_exceeded",
            "customer_budget_exceeded",
            SessionRejection.BUDGET_EXCEEDED.errorCode(),
            SessionRejection.RUN_BUDGET_EXCEEDED.errorCode(),
            SessionRejection.TURN_LIMIT.errorCode(),
            SessionRejection.RUN_STEP_LIMIT.errorCode(),
            SessionRejection.TOOL_LOOP.errorCode());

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

    /**
     * Transient is what the router itself would retry and fail over, with
     * one exception: a denial the gateway makes by its own rules and will
     * make again however often the call is repeated. Those share the 429
     * of a rate limit, so the error code decides, not the status.
     */
    private static boolean isTransient(ProviderResponse.ProviderError error) {
        return !DENIALS_A_RETRY_CANNOT_LIFT.contains(error.errorCode()) && FailureClassifier.failsOver(error);
    }
}
