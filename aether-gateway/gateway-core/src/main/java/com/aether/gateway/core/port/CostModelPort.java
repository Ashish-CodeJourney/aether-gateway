package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ModelPricing;

import java.util.Optional;

/** The configurable price of each provider and model; empty when no price is set for the pair. */
public interface CostModelPort {
    Optional<ModelPricing> pricingFor(String provider, String model);

    /**
     * The price for a call that has no output, such as an embedding, where
     * only the input price counts. An entry that has no usable output price,
     * and so gives {@link #pricingFor} nothing, can still have one.
     */
    default Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
        return pricingFor(provider, model);
    }

    /**
     * Whether the price list has an entry for the pair that cannot be used,
     * for a call that has output, because a price is missing from it or negative. {@link #pricingFor} is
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
            public Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
                return first.inputOnlyPricingFor(provider, model)
                        .or(() -> first.hasUnusableEntryFor(provider, model) ? Optional.empty() : fallback.inputOnlyPricingFor(provider, model));
            }

            @Override
            public boolean hasUnusableEntryFor(String provider, String model) {
                return first.hasUnusableEntryFor(provider, model)
                        || (first.pricingFor(provider, model).isEmpty() && fallback.hasUnusableEntryFor(provider, model));
            }
        };
    }
}
