package com.aether.gateway.core.domain.policy;

import java.util.Set;

/** Issue #32: the facts about a request that policy rules can match on. {@code temperature} is null when the client did not set it. */
public record PolicyRequest(Set<String> keyTags, String routeAlias, Double temperature) {

    public PolicyRequest {
        keyTags = keyTags == null ? Set.of() : Set.copyOf(keyTags);
    }
}
