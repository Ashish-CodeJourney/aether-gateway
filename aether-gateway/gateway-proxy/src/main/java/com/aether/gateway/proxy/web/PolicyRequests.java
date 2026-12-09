package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.policy.PolicyDecision;
import com.aether.gateway.core.domain.policy.PolicyRequest;
import com.aether.gateway.core.domain.policy.PolicySet;
import com.aether.gateway.core.port.MetricsPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Issue #32: builds the facts policy rules see (the key's tags, the alias
 * the client asked for, the parameters it set and every provider and model
 * on the route's chain) and logs and counts every rule that matched.
 */
final class PolicyRequests {

    private static final Logger log = LoggerFactory.getLogger(PolicyRequests.class);

    private PolicyRequests() {
    }

    static PolicyRequest forRoute(Optional<ApiKeyContext> key, String requestedAlias, Optional<RouteConfig> route,
                                  Double temperature, Integer maxTokens, Double topP) {
        List<ChainMember> chain = route.map(RouteConfig::chain).orElse(List.of());
        return new PolicyRequest(
                Set.copyOf(key.map(ApiKeyContext::tags).orElse(List.of())), requestedAlias, temperature, maxTokens, topP,
                chain.stream().map(ChainMember::provider).collect(Collectors.toUnmodifiableSet()),
                chain.stream().map(ChainMember::model).collect(Collectors.toUnmodifiableSet()));
    }

    static PolicyDecision evaluateAndRecord(PolicySet policies, PolicyRequest request, Optional<ApiKeyContext> key, MetricsPort metrics) {
        PolicyDecision decision = policies.evaluate(request);
        String keyId = key.map(ApiKeyContext::keyId).orElse("anonymous");
        switch (decision) {
            case PolicyDecision.Denied denied -> {
                log.warn("policy rule {} denied a request from key {} for route {}: {}", denied.ruleId(), keyId, request.routeAlias(), denied.reason());
                metrics.recordPolicyMatch(denied.ruleId(), "deny");
            }
            case PolicyDecision.WouldDeny wouldDeny -> {
                log.info("policy rule {} would have denied a request from key {} for route {} (dry run): {}",
                        wouldDeny.ruleId(), keyId, request.routeAlias(), wouldDeny.reason());
                metrics.recordPolicyMatch(wouldDeny.ruleId(), "would_deny");
            }
            case PolicyDecision.Allowed allowed -> allowed.forcedBy().forEach(ruleId -> {
                log.info("policy rule {} forced parameters on a request from key {} for route {}", ruleId, keyId, request.routeAlias());
                metrics.recordPolicyMatch(ruleId, "force");
            });
        }
        return decision;
    }
}
