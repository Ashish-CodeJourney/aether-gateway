package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.OptionalDouble;

/**
 * F4.7: per-route cache settings from routing.yaml's optional {@code cache:} block (PRD section 7's example).
 * An empty {@code threshold} means the route defers to the global {@code aether.cache.default-threshold};
 * {@code semantic} false means exact-match caching only, with no embedding or similarity search.
 * {@code template} true (issue #112) treats the system prompt as a template: the cache keys on its identity plus the
 * other turns, and semantic matching embeds only those other turns.
 */
public record RouteCacheConfig(boolean enabled, OptionalDouble threshold, Duration ttl, boolean semantic, boolean template) {

    public static final RouteCacheConfig DISABLED = new RouteCacheConfig(false, OptionalDouble.empty(), Duration.ZERO, false, false);

    public RouteCacheConfig(boolean enabled, OptionalDouble threshold, Duration ttl, boolean semantic) {
        this(enabled, threshold, ttl, semantic, false);
    }
}
