package com.aether.gateway.core.domain.policy;

import java.util.Set;
import java.util.function.Function;

/**
 * Issue #32: every condition that is set must hold for a rule to match;
 * an empty set or a null limit matches anything.
 *
 * @param keyTags           the key carries at least one of these tags
 * @param routeAliases      the requested route alias is one of these
 * @param routeAliasesNotIn the requested route alias is none of these
 * @param temperatureAbove  the request sets a temperature strictly above this
 * @param maxTokensAbove    the request sets max_tokens strictly above this
 * @param topPAbove         the request sets top_p strictly above this
 * @param models            the route can dispatch to at least one of these upstream models
 * @param providers         the route can dispatch to at least one of these providers
 * @param providersNotIn    the route can dispatch to at least one provider outside these
 * @param regions           the route can dispatch to a provider in at least one of these regions
 * @param regionsNotIn      the route can dispatch to a provider outside these regions (an undeclared region is outside every region)
 */
public record PolicyMatch(Set<String> keyTags, Set<String> routeAliases, Set<String> routeAliasesNotIn, Double temperatureAbove,
                          Integer maxTokensAbove, Double topPAbove, Set<String> models, Set<String> providers, Set<String> providersNotIn,
                          Set<String> regions, Set<String> regionsNotIn) {

    public PolicyMatch {
        keyTags = copy(keyTags);
        routeAliases = copy(routeAliases);
        routeAliasesNotIn = copy(routeAliasesNotIn);
        models = copy(models);
        providers = copy(providers);
        providersNotIn = copy(providersNotIn);
        regions = copy(regions);
        regionsNotIn = copy(regionsNotIn);
    }

    public PolicyMatch(Set<String> keyTags, Set<String> routeAliases, Set<String> routeAliasesNotIn, Double temperatureAbove) {
        this(keyTags, routeAliases, routeAliasesNotIn, temperatureAbove, null, null, null, null, null, null, null);
    }

    public static Builder builder() {
        return new Builder();
    }

    boolean matches(PolicyRequest request, Function<String, String> regionOf) {
        return (keyTags.isEmpty() || request.keyTags().stream().anyMatch(keyTags::contains))
                && (routeAliases.isEmpty() || routeAliases.contains(request.routeAlias()))
                && !routeAliasesNotIn.contains(request.routeAlias())
                && above(request.temperature(), temperatureAbove)
                && above(request.maxTokens() == null ? null : request.maxTokens().doubleValue(),
                        maxTokensAbove == null ? null : maxTokensAbove.doubleValue())
                && above(request.topP(), topPAbove)
                && (models.isEmpty() || request.models().stream().anyMatch(models::contains))
                && (providers.isEmpty() || request.providers().stream().anyMatch(providers::contains))
                && (providersNotIn.isEmpty() || request.providers().stream().anyMatch(p -> !providersNotIn.contains(p)))
                && (regions.isEmpty() || request.providers().stream().map(regionOf).anyMatch(r -> r != null && regions.contains(r)))
                && (regionsNotIn.isEmpty() || request.providers().stream().map(regionOf).anyMatch(r -> r == null || !regionsNotIn.contains(r)));
    }

    private static boolean above(Double value, Double limit) {
        return limit == null || (value != null && value > limit);
    }

    private static Set<String> copy(Set<String> values) {
        return values == null ? Set.of() : Set.copyOf(values);
    }

    public static final class Builder {
        private Set<String> keyTags;
        private Set<String> routeAliases;
        private Set<String> routeAliasesNotIn;
        private Double temperatureAbove;
        private Integer maxTokensAbove;
        private Double topPAbove;
        private Set<String> models;
        private Set<String> providers;
        private Set<String> providersNotIn;
        private Set<String> regions;
        private Set<String> regionsNotIn;

        public Builder keyTags(Set<String> value) {
            keyTags = value;
            return this;
        }

        public Builder routeAliases(Set<String> value) {
            routeAliases = value;
            return this;
        }

        public Builder routeAliasesNotIn(Set<String> value) {
            routeAliasesNotIn = value;
            return this;
        }

        public Builder temperatureAbove(Double value) {
            temperatureAbove = value;
            return this;
        }

        public Builder maxTokensAbove(Integer value) {
            maxTokensAbove = value;
            return this;
        }

        public Builder topPAbove(Double value) {
            topPAbove = value;
            return this;
        }

        public Builder models(Set<String> value) {
            models = value;
            return this;
        }

        public Builder providers(Set<String> value) {
            providers = value;
            return this;
        }

        public Builder providersNotIn(Set<String> value) {
            providersNotIn = value;
            return this;
        }

        public Builder regions(Set<String> value) {
            regions = value;
            return this;
        }

        public Builder regionsNotIn(Set<String> value) {
            regionsNotIn = value;
            return this;
        }

        public PolicyMatch build() {
            return new PolicyMatch(keyTags, routeAliases, routeAliasesNotIn, temperatureAbove, maxTokensAbove, topPAbove,
                    models, providers, providersNotIn, regions, regionsNotIn);
        }
    }
}
