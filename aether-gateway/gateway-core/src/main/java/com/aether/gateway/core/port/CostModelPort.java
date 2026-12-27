package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ModelPricing;

import java.util.Optional;

/** The configurable price of each provider and model; empty when no price is set for the pair. */
public interface CostModelPort {
    Optional<ModelPricing> pricingFor(String provider, String model);
}
