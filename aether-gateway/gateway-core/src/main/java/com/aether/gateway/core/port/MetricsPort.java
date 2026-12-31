package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.tiering.TierDecision;

import java.time.Duration;
import java.util.Map;

/** Receives the gateway's metrics. gateway-observability implements this against Micrometer. */
public interface MetricsPort {

    void recordRequest(RequestMetrics metrics);

    /** Current breaker state per (provider, model), for the breaker-state-timeline dashboard panel. */
    void recordBreakerState(String provider, String model, String state);

    /**
     * Whether the gateway has no credentials for a provider
     * in the routing policy, for the {@code aether_gateway_provider_credentials_missing} gauge.
     */
    default void recordProviderCredentialsMissing(String provider, boolean missing) {
    }

    /**
     * Whether a provider is held back because its host has
     * not resolved or resolves to an address the gateway may not open,
     * for the {@code aether_gateway_provider_address_unverified} gauge.
     */
    default void recordProviderAddressUnverified(String provider, boolean unverified) {
    }

    /**
     * A provider refused the gateway's own credentials, for the
     * {@code aether_gateway_provider_auth_failures_total} counter.
     */
    default void recordProviderAuthFailed(String provider) {
    }

    /**
     * A request was taken to another provider because this one had asked
     * an earlier request to come back later, for the
     * {@code aether_gateway_provider_passed_over_total} counter.
     */
    default void recordProviderPassedOver(String provider) {
    }

    void streamStarted();

    void streamEnded();

    void sessionRejected(String reason);

    void unpricedRequest(String provider, String model);

    void recordPiiDetections(Map<PiiCategory, Long> detections, PiiMode action);

    void recordMcpToolCall(String server, String tool, McpCallOutcome outcome, Duration duration);

    /** One tiered-route decision, including shadow-mode ones that were recorded but not acted on. */
    default void recordTierDecision(String routeAlias, TierDecision decision) {
    }

    /** One judge verdict on a semantic cache near-match, and how long the judge took. */
    default void recordCacheVerification(String routeAlias, com.aether.gateway.core.domain.cache.SemanticCacheJudge.Verdict verdict, Duration latency) {
    }

    /** Estimated USD a tiered request saved against always using the strong tier (zero when it did not). */
    default void recordTierSavings(String routeAlias, double savedUsd) {
    }

    /** A shadow mirror's outcome for a route: ok, error, skipped_budget or dropped. */
    default void recordShadow(String routeAlias, String outcome) {
    }

    /** Spend on a route's shadow (candidate plus judge) calls, charged to its shadow budget. */
    default void recordShadowCost(String routeAlias, double costUsd) {
    }

    /** One request assigned to an arm of an A/B route. */
    default void recordAbAssignment(String routeAlias, String arm) {
    }

    /** One request attributed to a product feature and what it cost; customer ids stay off metrics (cardinality). */
    default void recordFeatureRequest(String featureId, double costUsd) {
    }

    /** Bytes of older bulky content a key's trim-mode payload limits replaced with placeholders. */
    default void recordPayloadTrimmed(long bytes) {
    }

    /** One optimisation step applied to a request, with its estimated prompt tokens saved. */
    default void recordOptimisation(String step, long tokensSaved) {
    }

    /** A response revealed the route's per-request canary marker; {@code action} is flag or block. */
    default void recordCanaryLeak(String route, com.aether.gateway.core.domain.canary.CanaryMode action) {
    }

    /** Prompt-injection signals found in tool results, counted per rule, with the action the key's policy took. */
    default void recordToolResultInjection(Map<String, Long> detections, InjectionMode action) {
    }

    /** One consultation of the optional tool-result classifier: injection, clean, fail_open or fail_closed. */
    default void recordToolResultClassifier(String outcome) {
    }

    /** A recognised key refused before any quota or provider call; {@code reason} is ip_not_allowed or key_paused_anomaly. */
    default void recordKeyRefusal(String reason) {
    }

    /**
     * The quota of a finished request could not be settled as it should.
     * When its store failed, {@code what} is {@code concurrency_slot} or
     * {@code customer_budget}, which stay held until they expire, or
     * {@code tokens}, which stay counted against the key's month. It is
     * {@code late_usage} when the provider reported tokens after the
     * reservation of an abandoned request had already been given back, and
     * {@code renewal} when a round of keeping what running requests hold
     * broke off unexpectedly.
     */
    default void recordQuotaSettleFailure(String what) {
    }

    /** A key's spend spiked past its anomaly threshold; {@code action} is alert or block. */
    default void recordSpendAnomaly(com.aether.gateway.core.domain.anomaly.AnomalyAction action) {
    }

    /** A policy rule matched a request; outcome is deny, would_deny or force. */
    default void recordPolicyMatch(String ruleId, String outcome) {
    }

    /** A batch was submitted to {@code provider}. */
    default void recordBatchCreated(String provider) {
    }

    /** A batch ended with {@code status} and was settled against the key's budget with its usage and batch-priced cost. */
    default void recordBatchSettled(String provider, String status, long inputTokens, long outputTokens, double costUsd) {
    }
}
