package com.aether.gateway.core.domain.policy;

import java.util.Set;

/**
 * Issue #32: every condition that is set must hold for a rule to match;
 * an empty set or a null limit matches anything.
 *
 * @param keyTags           the key carries at least one of these tags
 * @param routeAliases      the requested route alias is one of these
 * @param routeAliasesNotIn the requested route alias is none of these
 * @param temperatureAbove  the request sets a temperature strictly above this
 */
public record PolicyMatch(Set<String> keyTags, Set<String> routeAliases, Set<String> routeAliasesNotIn, Double temperatureAbove) {

    public PolicyMatch {
        keyTags = keyTags == null ? Set.of() : Set.copyOf(keyTags);
        routeAliases = routeAliases == null ? Set.of() : Set.copyOf(routeAliases);
        routeAliasesNotIn = routeAliasesNotIn == null ? Set.of() : Set.copyOf(routeAliasesNotIn);
    }

    boolean matches(PolicyRequest request) {
        return (keyTags.isEmpty() || request.keyTags().stream().anyMatch(keyTags::contains))
                && (routeAliases.isEmpty() || routeAliases.contains(request.routeAlias()))
                && !routeAliasesNotIn.contains(request.routeAlias())
                && (temperatureAbove == null || (request.temperature() != null && request.temperature() > temperatureAbove));
    }
}
