package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * F4.7: per-route cache settings from routing.yaml's optional {@code cache:} block (PRD section 7's example).
 * An empty {@code threshold} means the route defers to the global {@code aether.cache.default-threshold};
 * {@code semantic} false means exact-match caching only, with no embedding or similarity search.
 * {@code template} true (issue #112) treats the system prompt as a template: the cache keys on its identity plus the
 * other turns, and semantic matching embeds only those other turns.
 * Issue #111: a {@code verify} judge route must confirm every semantic near-match before it is served.
 */
public record RouteCacheConfig(
        boolean enabled, OptionalDouble threshold, Duration ttl, boolean semantic, boolean template, Optional<Verify> verify) {

    public static final RouteCacheConfig DISABLED = new RouteCacheConfig(false, OptionalDouble.empty(), Duration.ZERO, false, false);

    /** Issue #111: the judge route asked to confirm a semantic near-match, and how long it may take. */
    public record Verify(String route, Duration timeout) {
        public Verify {
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(timeout, "timeout");
        }
    }

    public RouteCacheConfig {
        Objects.requireNonNull(verify, "verify");
    }

    public RouteCacheConfig(boolean enabled, OptionalDouble threshold, Duration ttl, boolean semantic, boolean template) {
        this(enabled, threshold, ttl, semantic, template, Optional.empty());
    }

    public RouteCacheConfig(boolean enabled, OptionalDouble threshold, Duration ttl, boolean semantic, Optional<Verify> verify) {
        this(enabled, threshold, ttl, semantic, false, verify);
    }

    public RouteCacheConfig(boolean enabled, OptionalDouble threshold, Duration ttl, boolean semantic) {
        this(enabled, threshold, ttl, semantic, false, Optional.empty());
    }
}
