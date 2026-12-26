package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The routing policy a test gateway hands the real router: named adapters
 * and routes held in memory.
 *
 * <p>Seam for routing.yaml-driven wiring (issue #170): once the pluggable
 * {@code ProviderAdapterFactory} exists, a harness built from a
 * routing.yaml only has to produce these two maps, by parsing the file
 * with the router's own parser and resolving each provider through a
 * factory that returns the test's {@link MockLlm} for it. Nothing else in
 * the gateway needs to change.
 */
final class HarnessRouting implements RoutingSource {

    private final Map<String, ProviderAdapter> adapters;
    private final Map<String, RouteConfig> routes;

    HarnessRouting(Map<String, ProviderAdapter> adapters, Map<String, RouteConfig> routes) {
        this.adapters = adapters;
        this.routes = routes;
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

    private RouteConfig everyProviderInOrder(String model) {
        List<ChainMember> chain = adapters.keySet().stream().map(provider -> new ChainMember(provider, model, null)).toList();
        return new RouteConfig(model, chain);
    }
}
