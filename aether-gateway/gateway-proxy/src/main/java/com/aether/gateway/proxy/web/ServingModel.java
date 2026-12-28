package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.port.CostModelPort;

import java.util.Optional;

/**
 * The provider and upstream model whose price applies to a request. For an
 * answer it is the attempt that produced it, and a route may list one
 * provider with several models, so the provider's name alone is not enough.
 */
record ServingModel(String provider, String model) {

    /** Nothing served the request: it was refused, it failed, or the answer came from the cache. */
    static final ServingModel NONE = new ServingModel(null, null);

    static ServingModel of(ProviderResponse.Completion completion) {
        return new ServingModel(completion.servedByProvider(), completion.servedModel());
    }

    static ServingModel of(StreamAttribution attribution) {
        return new ServingModel(attribution.servedByProvider(), attribution.servedModel());
    }

    /**
     * This, with what the answer does not say taken from its route. An
     * answer that names only its provider gets that provider's first model
     * on the route. With no provider at all, it is the route's first member:
     * what the request would have cost had it been sent.
     */
    ServingModel on(Optional<RouteConfig> route) {
        if (provider != null && model != null) {
            return this;
        }
        return route.flatMap(known -> known.chain().stream()
                        .filter(member -> provider == null || member.provider().equals(provider))
                        .findFirst())
                .map(member -> new ServingModel(member.provider(), member.model()))
                .orElse(this);
    }

    /**
     * Prices are configured per (provider, upstream model), and an entry may
     * instead name the route alias, which prices whatever the route serves.
     * An alias entry does not apply when the model's own entry is unusable,
     * nor when the alias is also the name of another model on the route:
     * then it is that model's price.
     */
    Optional<ModelPricing> pricing(CostModelPort prices, String routeAlias, Optional<RouteConfig> route) {
        if (provider == null) {
            return Optional.empty();
        }
        if (model == null) {
            return prices.pricingFor(provider, routeAlias);
        }
        return prices.pricingFor(provider, model)
                .or(() -> prices.hasUnusableEntryFor(provider, model) || namesAModelOf(route, routeAlias)
                        ? Optional.empty()
                        : prices.pricingFor(provider, routeAlias));
    }

    private static boolean namesAModelOf(Optional<RouteConfig> route, String alias) {
        return route.stream().flatMap(known -> known.chain().stream()).map(ChainMember::model).anyMatch(alias::equals);
    }
}
