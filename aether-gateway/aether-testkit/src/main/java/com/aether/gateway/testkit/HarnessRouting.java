package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The routing policy a test gateway hands the real router: named adapters
 * and routes held in memory.
 *
 * <p>These maps are all the router needs from a routing policy. The
 * harness builds them in code and does not read a routing.yaml.
 */
final class HarnessRouting implements RoutingSource {

    private final Map<String, ProviderAdapter> adapters;
    private final Map<String, RouteConfig> routes;
    private final Map<String, TimeoutOverrides> timeouts;

    HarnessRouting(Map<String, ProviderAdapter> adapters, Map<String, RouteConfig> routes, Map<String, TimeoutOverrides> timeouts) {
        this.adapters = adapters;
        this.routes = routes;
        this.timeouts = timeouts;
    }

    @Override
    public Optional<RouteConfig> routeFor(String alias) {
        if (routes.isEmpty()) {
            return Optional.of(everyProviderInOrder(alias));
        }
        return Optional.ofNullable(routes.get(alias));
    }

    @Override
    public Optional<ProviderAdapter> adapterFor(String providerName) {
        return Optional.ofNullable(adapters.get(providerName));
    }

    @Override
    public Map<String, RouteConfig> allRoutes() {
        return routes;
    }

    @Override
    public TimeoutOverrides timeoutsFor(String providerName) {
        return timeouts.getOrDefault(providerName, TimeoutOverrides.NONE);
    }

    private RouteConfig everyProviderInOrder(String model) {
        List<ChainMember> chain = adapters.keySet().stream().map(provider -> new ChainMember(provider, model, null)).toList();
        return new RouteConfig(model, chain);
    }
}
