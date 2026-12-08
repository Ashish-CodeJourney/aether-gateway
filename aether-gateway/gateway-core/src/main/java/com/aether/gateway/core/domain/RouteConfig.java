package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.experiment.AbPolicy;
import com.aether.gateway.core.domain.tiering.TierPolicy;

import java.util.List;
import java.util.Optional;

/**
 * F2.3: a routing.yaml route entry, model alias to an ordered provider chain, plus F4.7's optional per-route cache config.
 * Issue #28: a tiered route has no chain of its own; {@code tiering} names the cheap and strong routes it chooses between.
 * Issue #29: an A/B route has no chain of its own either; {@code abSplit} names the routes it splits traffic between.
 */
public record RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering,
                          Optional<AbPolicy> abSplit) {
    public RouteConfig {
        chain = List.copyOf(chain);
        if (cache == null) {
            cache = RouteCacheConfig.DISABLED;
        }
        if (tiering == null) {
            tiering = Optional.empty();
        }
        if (abSplit == null) {
            abSplit = Optional.empty();
        }
    }

    public RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering) {
        this(alias, chain, cache, tiering, Optional.empty());
    }

    public RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache) {
        this(alias, chain, cache, Optional.empty());
    }

    public RouteConfig(String alias, List<ChainMember> chain) {
        this(alias, chain, RouteCacheConfig.DISABLED);
    }

    public static RouteConfig tiered(String alias, TierPolicy policy) {
        return new RouteConfig(alias, List.of(), RouteCacheConfig.DISABLED, Optional.of(policy));
    }

    public static RouteConfig ab(String alias, AbPolicy policy) {
        return new RouteConfig(alias, List.of(), RouteCacheConfig.DISABLED, Optional.empty(), Optional.of(policy));
    }

    public boolean isChainRoute() {
        return tiering.isEmpty() && abSplit.isEmpty();
    }
}
