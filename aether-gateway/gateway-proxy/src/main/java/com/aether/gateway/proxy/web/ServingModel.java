package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.port.CostModelPort;

import java.util.Optional;
import java.util.function.BiFunction;

/**
 * The provider and upstream model whose price applies to a request. For an
 * answer it is the attempt that produced it, and a route may list one
 * provider with several models, so the provider's name alone is not enough.
 */
record ServingModel(String provider, String model) {

    /** Nothing served the request: it was refused, it failed, or the answer came from the cache. */
    static final ServingModel NONE = new ServingModel(null, null);

    static ServingModel of(ProviderResponse.Completion completion) {
        return of(completion.endedBy());
    }

    static ServingModel of(StreamAttribution attribution) {
        return of(attribution.endedBy());
    }

    /** The attempt that ended a request, by its answer or by its failure, as the router states it. */
    static ServingModel of(Optional<EndedBy> endedBy) {
        return endedBy.map(ended -> new ServingModel(ended.provider(), ended.model())).orElse(NONE);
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
     * nor when the alias is also another model that this same provider has on
     * the route: then it is that model's price. With another provider the
     * alias is only this model's common name, as in a route that fails over
     * from {@code claude-sonnet-4-5} to the same model under Bedrock's id.
     */
    Optional<ModelPricing> pricing(CostModelPort prices, String routeAlias, Optional<RouteConfig> route) {
        return pricing(prices::pricingFor, prices, routeAlias, route);
    }

    /** The same for a call without output, such as an embedding. */
    Optional<ModelPricing> inputOnlyPricing(CostModelPort prices, String routeAlias, Optional<RouteConfig> route) {
        return pricing(prices::inputOnlyPricingFor, prices, routeAlias, route);
    }

    private Optional<ModelPricing> pricing(BiFunction<String, String, Optional<ModelPricing>> priceOf, CostModelPort prices,
                                           String routeAlias, Optional<RouteConfig> route) {
        if (provider == null) {
            return Optional.empty();
        }
        if (model == null) {
            return priceOf.apply(provider, routeAlias);
        }
        return priceOf.apply(provider, model)
                .or(() -> prices.hasUnusableEntryFor(provider, model) || isAnotherModelOfThisProvider(routeAlias, route)
                        ? Optional.empty()
                        : priceOf.apply(provider, routeAlias));
    }

    private boolean isAnotherModelOfThisProvider(String alias, Optional<RouteConfig> route) {
        return !alias.equals(model) && route.stream().flatMap(known -> known.chain().stream())
                .anyMatch(member -> member.provider().equals(provider) && member.model().equals(alias));
    }
}
