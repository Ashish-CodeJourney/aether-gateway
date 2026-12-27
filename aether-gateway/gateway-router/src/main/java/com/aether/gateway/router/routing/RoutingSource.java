package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.ProviderAdapter;

import java.util.Map;
import java.util.Optional;

/** What {@link com.aether.gateway.router.resilience.ResilientRouter} needs from the routing policy; implemented by {@link RoutingPolicyRepository}, faked directly in tests. */
public interface RoutingSource {
    Optional<RouteConfig> routeFor(String alias);

    Optional<ProviderAdapter> adapterFor(String providerName);

    /** F8.2: the full current routing policy, for the admin API's read-only {@code GET /admin/routes}. */
    Map<String, RouteConfig> allRoutes();

    /**
     * Issue #193: the limits a provider sets for itself in its
     * {@code timeouts:} block. A source that has none, as every source
     * written before the limits existed, inherits them all.
     */
    default TimeoutOverrides timeoutsFor(String providerName) {
        return TimeoutOverrides.NONE;
    }
}
