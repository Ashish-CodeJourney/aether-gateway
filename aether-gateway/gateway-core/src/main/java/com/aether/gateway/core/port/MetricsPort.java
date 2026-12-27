package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.tiering.TierDecision;

import java.time.Duration;
import java.util.Map;

/** F6.1: driven port for metrics emission. gateway-observability implements this against Micrometer. */
public interface MetricsPort {

    void recordRequest(RequestMetrics metrics);

    /** F3.8/F6.1: current breaker state per (provider, model), for the breaker-state-timeline dashboard panel. */
    void recordBreakerState(String provider, String model, String state);

    /**
     * Issue #198: whether the gateway has no credentials for a provider
     * in the routing policy, for the {@code aether_gateway_provider_credentials_missing} gauge.
     */
    default void recordProviderCredentialsMissing(String provider, boolean missing) {
    }

    /**
     * Issue #199: whether a provider is held back because its host has
     * not resolved or resolves to an address the gateway may not open,
     * for the {@code aether_gateway_provider_address_unverified} gauge.
     */
    default void recordProviderAddressUnverified(String provider, boolean unverified) {
    }

    void streamStarted();

    void streamEnded();

    void sessionRejected(String reason);

    void unpricedRequest(String provider, String model);

    void recordPiiDetections(Map<PiiCategory, Long> detections, PiiMode action);

    void recordMcpToolCall(String server, String tool, McpCallOutcome outcome, Duration duration);

    /** Issue #28: one tiered-route decision, including shadow-mode ones that were recorded but not acted on. */
    default void recordTierDecision(String routeAlias, TierDecision decision) {
    }

    /** Issue #111: one judge verdict on a semantic cache near-match, and how long the judge took. */
    default void recordCacheVerification(String routeAlias, com.aether.gateway.core.domain.cache.SemanticCacheJudge.Verdict verdict, Duration latency) {
    }

    /** Issue #28: estimated USD a tiered request saved against always using the strong tier (zero when it did not). */
    default void recordTierSavings(String routeAlias, double savedUsd) {
    }

    /** Issue #29: one request assigned to an arm of an A/B route. */
    /** Issue #29: a shadow mirror's outcome for a route: ok, error, skipped_budget or dropped. */
    default void recordShadow(String routeAlias, String outcome) {
    }

    /** Issue #29: spend on a route's shadow (candidate plus judge) calls, charged to its shadow budget. */
    default void recordShadowCost(String routeAlias, double costUsd) {
    }

    default void recordAbAssignment(String routeAlias, String arm) {
    }

    /** Issue #109: one request attributed to a product feature and what it cost; customer ids stay off metrics (cardinality). */
    default void recordFeatureRequest(String featureId, double costUsd) {
    }

    /** Issue #35: bytes of older bulky content a key's trim-mode payload limits replaced with placeholders. */
    default void recordPayloadTrimmed(long bytes) {
    }

    /** Issue #113: one optimisation step applied to a request, with its estimated prompt tokens saved. */
    default void recordOptimisation(String step, long tokensSaved) {
    }

    /** Issue #114: a response revealed the route's per-request canary marker; {@code action} is flag or block. */
    default void recordCanaryLeak(String route, com.aether.gateway.core.domain.canary.CanaryMode action) {
    }

    /** Issue #31: prompt-injection signals found in tool results, counted per rule, with the action the key's policy took. */
    default void recordToolResultInjection(Map<String, Long> detections, InjectionMode action) {
    }

    /** Issue #31: one consultation of the optional tool-result classifier: injection, clean, fail_open or fail_closed. */
    default void recordToolResultClassifier(String outcome) {
    }

    /** Issue #116: a recognised key refused before any quota or provider call; {@code reason} is ip_not_allowed or key_paused_anomaly. */
    default void recordKeyRefusal(String reason) {
    }

    /** Issue #116: a key's spend spiked past its anomaly threshold; {@code action} is alert or block. */
    default void recordSpendAnomaly(com.aether.gateway.core.domain.anomaly.AnomalyAction action) {
    }

    /** Issue #32: a policy rule matched a request; outcome is deny, would_deny or force. */
    default void recordPolicyMatch(String ruleId, String outcome) {
    }

    /** Issue #26: a batch was submitted to {@code provider}. */
    default void recordBatchCreated(String provider) {
    }

    /** Issue #26: a batch ended with {@code status} and was settled against the key's budget with its usage and batch-priced cost. */
    default void recordBatchSettled(String provider, String status, long inputTokens, long outputTokens, double costUsd) {
    }
}
