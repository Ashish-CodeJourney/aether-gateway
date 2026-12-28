package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ModelPricing;

import java.util.Optional;

/** The configurable price of each provider and model; empty when no price is set for the pair. */
public interface CostModelPort {
    Optional<ModelPricing> pricingFor(String provider, String model);

    /**
     * Whether the price list has an entry for the pair that cannot be used,
     * because a price is missing from it or negative. {@link #pricingFor} is
     * empty then, and no other price may stand in for it: someone meant to
     * price this model, and the cost is unknown until the entry is put right.
     */
    default boolean hasUnusableEntryFor(String provider, String model) {
        return false;
    }

    /** These prices first, and {@code fallback} for a provider and model they have no entry for. */
    default CostModelPort withFallback(CostModelPort fallback) {
        CostModelPort first = this;
        return new CostModelPort() {
            @Override
            public Optional<ModelPricing> pricingFor(String provider, String model) {
                return first.pricingFor(provider, model)
                        .or(() -> first.hasUnusableEntryFor(provider, model) ? Optional.empty() : fallback.pricingFor(provider, model));
            }

            @Override
            public boolean hasUnusableEntryFor(String provider, String model) {
                return first.hasUnusableEntryFor(provider, model)
                        || (first.pricingFor(provider, model).isEmpty() && fallback.hasUnusableEntryFor(provider, model));
            }
        };
    }
}
