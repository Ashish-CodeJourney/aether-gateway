package com.aether.gateway.observability;

import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.port.CostModelPort;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * The price list the gateway ships, carried inside this module's jar: the
 * build copies the repository's cost-model.yaml into it, so there is one
 * list and a release of the libraries has the prices of the same release
 * of the gateway.
 */
public final class BuiltInPrices implements CostModelPort {

    private static final String RESOURCE = "built-in-prices.yaml";

    private final PriceList prices;

    public BuiltInPrices() {
        this.prices = new CostModelYamlParser().read(shippedYaml());
    }

    @Override
    public Optional<ModelPricing> pricingFor(String provider, String model) {
        return prices.pricingFor(provider, model);
    }

    @Override
    public Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
        return prices.inputOnlyPricingFor(provider, model);
    }

    @Override
    public boolean hasUnusableEntryFor(String provider, String model) {
        return prices.hasUnusableEntryFor(provider, model);
    }

    private static String shippedYaml() {
        try (InputStream yaml = BuiltInPrices.class.getResourceAsStream(RESOURCE)) {
            if (yaml == null) {
                throw new IllegalStateException("The built-in price list " + RESOURCE + " is missing from the jar");
            }
            return new String(yaml.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the built-in price list", e);
        }
    }
}
