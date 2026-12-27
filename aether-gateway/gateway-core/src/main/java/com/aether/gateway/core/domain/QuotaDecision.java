package com.aether.gateway.core.domain;

/**
 * Outcome of a quota check, made atomically before dispatch.
 * {@code Allowed} carries the reservation id needed to reconcile actual
 * usage afterward.
 */
public sealed interface QuotaDecision permits QuotaDecision.Allowed, QuotaDecision.Rejected {

    record Allowed(String requestId, long remainingMonthlyTokens, boolean nearMonthlyLimit) implements QuotaDecision {
    }

    /** {@code reason} is one of "rps_exceeded", "budget_exceeded", "concurrency_exceeded", or "quota_store_unavailable" (the check fails closed). */
    record Rejected(String reason, long remainingMonthlyTokens) implements QuotaDecision {
    }
}
