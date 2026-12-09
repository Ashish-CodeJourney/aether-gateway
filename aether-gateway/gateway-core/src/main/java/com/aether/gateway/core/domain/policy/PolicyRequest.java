package com.aether.gateway.core.domain.policy;

import java.util.Set;

/**
 * Issue #32: the facts about a request that policy rules can match on.
 * Parameters are null when the client did not set them. {@code providers}
 * and {@code models} are every provider and upstream model the route can
 * dispatch to (its whole fallback chain); empty when the route is unknown.
 */
public record PolicyRequest(Set<String> keyTags, String routeAlias, Double temperature, Integer maxTokens, Double topP,
                            Set<String> providers, Set<String> models) {

    public PolicyRequest {
        keyTags = keyTags == null ? Set.of() : Set.copyOf(keyTags);
        providers = providers == null ? Set.of() : Set.copyOf(providers);
        models = models == null ? Set.of() : Set.copyOf(models);
    }

    public PolicyRequest(Set<String> keyTags, String routeAlias, Double temperature) {
        this(keyTags, routeAlias, temperature, null, null, Set.of(), Set.of());
    }
}
