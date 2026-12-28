package com.aether.gateway.observability;

import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.CostModelReloadUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Loads cost-model.yaml from disk. A price change needs no redeploy:
 * {@link #reload()} re-reads the file (POST /admin/cost-model/reload),
 * the same pattern as the routing policy's hot reload. An entry with a
 * missing or negative price does not stop the load: its model has no
 * price for the calls that need it, and each load logs one warning for it.
 */
public class CostModelRepository implements CostModelPort, CostModelReloadUseCase {

    private static final Logger log = LoggerFactory.getLogger(CostModelRepository.class);

    private final Path configPath;
    private final CostModelYamlParser parser;
    private final Consumer<String> warnings;
    private final AtomicReference<PriceList> prices = new AtomicReference<>(PriceList.EMPTY);

    public CostModelRepository(Path configPath, CostModelYamlParser parser) {
        this(configPath, parser, log::warn);
    }

    CostModelRepository(Path configPath, CostModelYamlParser parser, Consumer<String> warnings) {
        this.configPath = configPath;
        this.parser = parser;
        this.warnings = warnings;
        reload();
    }

    public synchronized void reload() {
        try {
            String yamlText = Files.readString(configPath);
            PriceList loaded = parser.read(yamlText);
            prices.set(loaded);
            loaded.unusable().stream().map(this::warningFor).forEach(warnings);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load cost model from " + configPath, e);
        } catch (RuntimeException e) {
            // Malformed YAML, a wrong type or a non-numeric price: the
            // previous prices stay in force and the caller learns which
            // file is wrong, instead of a parser exception from deep inside.
            throw new IllegalArgumentException("Invalid cost model in " + configPath + ": " + e.getMessage(), e);
        }
    }

    @Override
    public Optional<ModelPricing> pricingFor(String provider, String model) {
        return prices.get().pricingFor(provider, model);
    }

    @Override
    public Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
        return prices.get().inputOnlyPricingFor(provider, model);
    }

    @Override
    public boolean hasUnusableEntryFor(String provider, String model) {
        return prices.get().hasUnusableEntryFor(provider, model);
    }

    private String warningFor(PriceList.Entry entry) {
        return "The price of provider '" + entry.provider() + "' model '" + entry.model() + "' in " + configPath + " is incomplete: "
                + String.join(", ", entry.problems()) + ". The cost of its answers is unknown until the entry has every price; write 0 for a price of nothing."
                + (entry.inputOnly().isPresent() ? " Embeddings need no output price and are priced." : "");
    }
}
