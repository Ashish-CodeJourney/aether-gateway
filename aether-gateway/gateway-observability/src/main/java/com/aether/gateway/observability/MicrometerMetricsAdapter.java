package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.domain.tiering.TierDecision;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Micrometer implementation of {@link MetricsPort}. Meter names
 * and tags here are the contract the Grafana dashboards
 * (grafana/dashboards/*.json) and prometheus.yml's scrape config are
 * written against; keep them in sync if either side changes.
 */
public class MicrometerMetricsAdapter implements MetricsPort {

    private final MeterRegistry registry;
    private final AtomicInteger inFlightStreams = new AtomicInteger(0);
    // Gauges need a stable backing object whose value Micrometer reads
    // on each scrape; calling MeterRegistry.gauge(name, tags, aNumber)
    // repeatedly with a fresh boxed value does NOT update the gauge
    // (gauges hold a weak reference to the object passed at first
    // registration, not the value), so one AtomicReference per distinct
    // tag combination is cached and registered exactly once, then
    // mutated in place on every subsequent call.
    private final Map<String, AtomicReference<Double>> breakerStateGauges = new ConcurrentHashMap<>();
    private final Map<String, AtomicReference<Double>> credentialsMissingGauges = new ConcurrentHashMap<>();
    private final Map<String, AtomicReference<Double>> addressUnverifiedGauges = new ConcurrentHashMap<>();

    public MicrometerMetricsAdapter(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("aether_gateway_in_flight_streams", inFlightStreams);
    }

    @Override
    public void recordRequest(RequestMetrics metrics) {
        Tags tags = Tags.of(
                "provider", nullToUnknown(metrics.provider()),
                "model", nullToUnknown(metrics.model()),
                "route", nullToUnknown(metrics.routeAlias()),
                "cache_outcome", nullToUnknown(metrics.cacheOutcome()),
                "status", nullToUnknown(metrics.status()));

        Counter.builder("aether_gateway_requests_total").tags(tags).register(registry).increment();

        Timer.builder("aether_gateway_request_duration")
                .tags(tags)
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry)
                .record(metrics.totalMs(), TimeUnit.MILLISECONDS);

        Counter.builder("aether_gateway_input_tokens_total").tags(tags).register(registry)
                .increment(metrics.inputTokens());
        Counter.builder("aether_gateway_output_tokens_total").tags(tags).register(registry)
                .increment(metrics.outputTokens());

        Tags costTags = Tags.of(
                "provider", nullToUnknown(metrics.provider()),
                "model", nullToUnknown(metrics.model()),
                "api_key", nullToUnknown(metrics.apiKeyId()));
        Counter.builder("aether_gateway_cost_usd_total").tags(costTags).register(registry)
                .increment(metrics.costUsd());
        Counter.builder("aether_gateway_savings_usd_total").tags(costTags).register(registry)
                .increment(metrics.savedUsd());
        Counter.builder("aether_gateway_provider_cache_savings_usd_total").tags(costTags).register(registry)
                .increment(metrics.providerCacheSavedUsd());
        Counter.builder("aether_gateway_provider_cache_write_tokens_total").tags(tags).register(registry)
                .increment(metrics.cacheWriteTokens());
        Counter.builder("aether_gateway_provider_cache_read_tokens_total").tags(tags).register(registry)
                .increment(metrics.cacheReadTokens());
    }

    @Override
    public void recordPiiDetections(Map<PiiCategory, Long> detections, PiiMode action) {
        detections.forEach((category, count) -> Counter.builder("aether_gateway_pii_detections_total")
                .tags("category", category.name().toLowerCase(Locale.ROOT), "action", action.wireName())
                .register(registry)
                .increment(count));
    }

    @Override
    public void recordToolResultInjection(Map<String, Long> detections, InjectionMode action) {
        detections.forEach((rule, count) -> Counter.builder("aether_gateway_tool_result_injection_total")
                .tags("rule", rule, "action", action.wireName())
                .register(registry)
                .increment(count));
    }

    @Override
    public void recordToolResultClassifier(String outcome) {
        Counter.builder("aether_gateway_tool_result_classifier_total")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    @Override
    public void recordPolicyMatch(String ruleId, String outcome) {
        Counter.builder("aether_gateway_policy_matches_total")
                .tags("rule", ruleId, "outcome", outcome)
                .register(registry)
                .increment();
    }

    @Override
    public void recordMcpToolCall(String server, String tool, McpCallOutcome outcome, Duration duration) {
        Counter.builder("aether_gateway_mcp_tool_calls_total")
                .tags("server", server, "tool", tool, "outcome", outcome.wireName())
                .register(registry)
                .increment();
        Timer.builder("aether_gateway_mcp_tool_call_duration")
                .tags("server", server, "outcome", outcome.wireName())
                .register(registry)
                .record(duration);
    }

    @Override
    public void recordBreakerState(String provider, String model, String state) {
        // Gauges keyed by (provider, model, state) at value 1 when that
        // is the current state, 0 otherwise, is the standard Prometheus
        // pattern for a small enum-valued state exposed as a timeline:
        // one time series per possible state, sum/max over them in the
        // dashboard query to reconstruct "what was the state at time T."
        for (String candidate : new String[] {"CLOSED", "OPEN", "HALF_OPEN"}) {
            String key = nullToUnknown(provider) + "|" + nullToUnknown(model) + "|" + candidate;
            AtomicReference<Double> value = breakerStateGauges.computeIfAbsent(key, k -> {
                var ref = new AtomicReference<>(0.0);
                registry.gauge("aether_gateway_breaker_state",
                        Tags.of("provider", nullToUnknown(provider), "model", nullToUnknown(model), "state", candidate),
                        ref, AtomicReference::get);
                return ref;
            });
            value.set(candidate.equals(state) ? 1.0 : 0.0);
        }
    }

    @Override
    public void recordProviderCredentialsMissing(String provider, boolean missing) {
        setProviderFlag(credentialsMissingGauges, "aether_gateway_provider_credentials_missing", provider, missing);
    }

    @Override
    public void recordProviderAddressUnverified(String provider, boolean unverified) {
        setProviderFlag(addressUnverifiedGauges, "aether_gateway_provider_address_unverified", provider, unverified);
    }

    @Override
    public void recordProviderAuthFailed(String provider) {
        Counter.builder("aether_gateway_provider_auth_failures_total")
                .tag("provider", nullToUnknown(provider))
                .register(registry)
                .increment();
    }

    @Override
    public void recordProviderPassedOver(String provider) {
        Counter.builder("aether_gateway_provider_passed_over_total")
                .tag("provider", nullToUnknown(provider))
                .register(registry)
                .increment();
    }

    private void setProviderFlag(Map<String, AtomicReference<Double>> gauges, String metric, String provider, boolean raised) {
        String name = nullToUnknown(provider);
        gauges.computeIfAbsent(name, k -> {
            var ref = new AtomicReference<>(0.0);
            registry.gauge(metric, Tags.of("provider", name), ref, AtomicReference::get);
            return ref;
        }).set(raised ? 1.0 : 0.0);
    }

    @Override
    public void streamStarted() {
        inFlightStreams.incrementAndGet();
    }

    @Override
    public void streamEnded() {
        inFlightStreams.decrementAndGet();
    }

    private String nullToUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    @Override
    public void recordPayloadTrimmed(long bytes) {
        Counter.builder("aether_gateway_payload_trimmed_bytes_total").baseUnit("bytes").register(registry).increment(bytes);
    }

    @Override
    public void recordCanaryLeak(String route, com.aether.gateway.core.domain.canary.CanaryMode action) {
        Counter.builder("aether_gateway_canary_leaks_total").tags("route", route, "action", action.wireName()).register(registry).increment();
    }

    @Override
    public void recordSpendAnomaly(com.aether.gateway.core.domain.anomaly.AnomalyAction action) {
        Counter.builder("aether_gateway_spend_anomalies_total").tag("action", action.wireName()).register(registry).increment();
    }

    @Override
    public void recordKeyRefusal(String reason) {
        Counter.builder("aether_gateway_key_refusals_total").tag("reason", reason).register(registry).increment();
    }

    @Override
    public void recordQuotaSettleFailure(String what) {
        Counter.builder("aether_gateway_quota_settle_failures_total").tag("what", what).register(registry).increment();
    }

    @Override
    public void recordOptimisation(String step, long tokensSaved) {
        Counter.builder("aether_gateway_optimisations_applied_total").tag("step", step).register(registry).increment();
        Counter.builder("aether_gateway_optimisation_tokens_saved_total").tag("step", step).register(registry).increment(tokensSaved);
    }

    @Override
    public void sessionRejected(String reason) {
        Counter.builder("aether_gateway_session_rejections_total").tag("reason", reason).register(registry).increment();
    }

    @Override
    public void unpricedRequest(String provider, String model) {
        Counter.builder("aether_gateway_unpriced_requests_total")
                .tag("provider", nullToUnknown(provider))
                .tag("model", nullToUnknown(model))
                .register(registry)
                .increment();
    }

    @Override
    public void recordTierDecision(String routeAlias, TierDecision decision) {
        Counter.builder("aether_gateway_tier_decisions_total")
                .tag("route", nullToUnknown(routeAlias))
                .tag("classified", decision.classified().label())
                .tag("tier", decision.effective().label())
                .tag("source", decision.source().label())
                .register(registry)
                .increment();
    }

    @Override
    public void recordCacheVerification(String routeAlias, com.aether.gateway.core.domain.cache.SemanticCacheJudge.Verdict verdict, Duration latency) {
        Counter.builder("aether_gateway_cache_verifications_total")
                .tag("route", nullToUnknown(routeAlias))
                .tag("outcome", verdict.label())
                .register(registry)
                .increment();
        Timer.builder("aether_gateway_cache_verification_duration")
                .tag("route", nullToUnknown(routeAlias))
                .register(registry)
                .record(latency);
    }

    @Override
    public void recordTierSavings(String routeAlias, double savedUsd) {
        Counter.builder("aether_gateway_tier_savings_usd_total")
                .tag("route", nullToUnknown(routeAlias))
                .register(registry)
                .increment(savedUsd);
    }

    @Override
    public void recordShadow(String routeAlias, String outcome) {
        Counter.builder("aether_gateway_shadow_requests_total")
                .tag("route", nullToUnknown(routeAlias))
                .tag("outcome", nullToUnknown(outcome))
                .register(registry)
                .increment();
    }

    @Override
    public void recordShadowCost(String routeAlias, double costUsd) {
        Counter.builder("aether_gateway_shadow_cost_usd_total")
                .tag("route", nullToUnknown(routeAlias))
                .register(registry)
                .increment(costUsd);
    }

    @Override
    public void recordAbAssignment(String routeAlias, String arm) {
        Counter.builder("aether_gateway_ab_assignments_total")
                .tag("route", nullToUnknown(routeAlias))
                .tag("arm", nullToUnknown(arm))
                .register(registry)
                .increment();
    }

    @Override
    public void recordFeatureRequest(String featureId, double costUsd) {
        Counter.builder("aether_gateway_feature_requests_total")
                .tag("feature", nullToUnknown(featureId))
                .register(registry)
                .increment();
        Counter.builder("aether_gateway_feature_cost_usd_total")
                .tag("feature", nullToUnknown(featureId))
                .register(registry)
                .increment(costUsd);
    }

    @Override
    public void recordBatchCreated(String provider) {
        Counter.builder("aether_gateway_batches_created_total")
                .tag("provider", nullToUnknown(provider))
                .register(registry)
                .increment();
    }

    @Override
    public void recordBatchSettled(String provider, String status, long inputTokens, long outputTokens, double costUsd) {
        String providerTag = nullToUnknown(provider);
        Counter.builder("aether_gateway_batches_settled_total")
                .tag("provider", providerTag)
                .tag("status", nullToUnknown(status))
                .register(registry)
                .increment();
        Counter.builder("aether_gateway_batch_tokens_total").tag("provider", providerTag).tag("direction", "input")
                .register(registry).increment(inputTokens);
        Counter.builder("aether_gateway_batch_tokens_total").tag("provider", providerTag).tag("direction", "output")
                .register(registry).increment(outputTokens);
        Counter.builder("aether_gateway_batch_cost_usd_total").tag("provider", providerTag)
                .register(registry).increment(costUsd);
    }
}
