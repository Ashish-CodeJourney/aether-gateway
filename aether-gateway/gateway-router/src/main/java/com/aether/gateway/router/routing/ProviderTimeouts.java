package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;

import java.util.List;

/**
 * Issue #193: the limits routing.yaml gives one provider. {@code own} is
 * the provider's {@code timeouts:} block. {@code longestOfItsRoutes} is,
 * for each limit, the longest value any route through the provider sets.
 *
 * <p>The two are kept apart because they are used at different levels.
 * The router judges every attempt by the route's limit first, then the
 * provider's own, then the global one. The provider's adapter, though,
 * is built once and serves every route, so its connections must allow
 * the longest of them: a route that gives a slow model ten minutes is
 * not cut at two by the HTTP client underneath it.
 */
public record ProviderTimeouts(TimeoutOverrides own, TimeoutOverrides longestOfItsRoutes) {

    public static final ProviderTimeouts NONE = new ProviderTimeouts(TimeoutOverrides.NONE, TimeoutOverrides.NONE);

    public ProviderTimeouts {
        own = own == null ? TimeoutOverrides.NONE : own;
        longestOfItsRoutes = longestOfItsRoutes == null ? TimeoutOverrides.NONE : longestOfItsRoutes;
    }

    public static ProviderTimeouts of(TimeoutOverrides own) {
        return own.isEmpty() ? NONE : new ProviderTimeouts(own, TimeoutOverrides.NONE);
    }

    ProviderTimeouts servingRoutes(List<TimeoutOverrides> routes) {
        return new ProviderTimeouts(own, routes.stream().reduce(TimeoutOverrides.NONE, TimeoutOverrides::longestOf));
    }

    /** The limits the provider's adapter is built with: the global ones, the provider's own over them, and never shorter than a route asks for. */
    public UpstreamTimeouts connection(UpstreamTimeouts global) {
        return global.with(own).atLeast(longestOfItsRoutes);
    }
}
