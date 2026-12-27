package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.canary.CanaryMode;
import com.aether.gateway.core.domain.optimise.OptimisationSettings;

import com.aether.gateway.core.domain.experiment.AbPolicy;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.domain.tiering.TierPolicy;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;

import java.util.List;
import java.util.Optional;

/**
 * F2.3: a routing.yaml route entry, model alias to an ordered provider chain, plus F4.7's optional per-route cache config.
 * Issue #28: a tiered route has no chain of its own; {@code tiering} names the cheap and strong routes it chooses between.
 * Issue #113: {@code optimise} holds the route's opt-in cost optimisations, all off by default.
 * Issue #114: {@code canary} says whether a per-request marker guards the system prompt against leakage (off by default).
 * Issue #29: an A/B route has no chain of its own either; {@code abSplit} names the routes it splits traffic between.
 * Issue #29: {@code shadow} optionally mirrors a share of the route's traffic to a candidate route (off by default).
 * Issue #193: {@code timeouts} holds the limits the route sets for calls made through it; a limit it leaves out is inherited.
 */
public record RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering,
                          Optional<AbPolicy> abSplit, OptimisationSettings optimise, CanaryMode canary,
                          Optional<ShadowPolicy> shadow, TimeoutOverrides timeouts) {
    public RouteConfig {
        if (timeouts == null) {
            timeouts = TimeoutOverrides.NONE;
        }
        if (shadow == null) {
            shadow = Optional.empty();
        }
        if (canary == null) {
            canary = CanaryMode.OFF;
        }
        if (optimise == null) {
            optimise = OptimisationSettings.OFF;
        }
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

    public RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering,
                       Optional<AbPolicy> abSplit, OptimisationSettings optimise, CanaryMode canary,
                       Optional<ShadowPolicy> shadow) {
        this(alias, chain, cache, tiering, abSplit, optimise, canary, shadow, TimeoutOverrides.NONE);
    }

    public RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering,
                       Optional<AbPolicy> abSplit, OptimisationSettings optimise, CanaryMode canary) {
        this(alias, chain, cache, tiering, abSplit, optimise, canary, Optional.empty());
    }

    public RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering,
                       Optional<AbPolicy> abSplit, OptimisationSettings optimise) {
        this(alias, chain, cache, tiering, abSplit, optimise, CanaryMode.OFF);
    }

    public RouteConfig(String alias, List<ChainMember> chain, RouteCacheConfig cache, Optional<TierPolicy> tiering,
                       Optional<AbPolicy> abSplit) {
        this(alias, chain, cache, tiering, abSplit, OptimisationSettings.OFF);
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

    /** Issue #113: the same route with its opt-in {@code optimise:} block. */
    public RouteConfig withOptimise(OptimisationSettings settings) {
        return new RouteConfig(alias, chain, cache, tiering, abSplit, settings, canary, shadow, timeouts);
    }

    /** Issue #114: the same route with its {@code canary:} mode. */
    public RouteConfig withCanary(CanaryMode mode) {
        return new RouteConfig(alias, chain, cache, tiering, abSplit, optimise, mode, shadow, timeouts);
    }

    /** Issue #29: the same route mirroring a share of its traffic to a candidate route. */
    public RouteConfig withShadow(Optional<ShadowPolicy> policy) {
        return new RouteConfig(alias, chain, cache, tiering, abSplit, optimise, canary, policy, timeouts);
    }

    /** Issue #193: the same route with the limits of its {@code timeouts:} block. */
    public RouteConfig withTimeouts(TimeoutOverrides limits) {
        return new RouteConfig(alias, chain, cache, tiering, abSplit, optimise, canary, shadow, limits);
    }

    public boolean isChainRoute() {
        return tiering.isEmpty() && abSplit.isEmpty();
    }
}
