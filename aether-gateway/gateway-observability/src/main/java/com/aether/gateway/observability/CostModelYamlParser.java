package com.aether.gateway.observability;

import com.aether.gateway.core.domain.ModelPricing;
import org.yaml.snakeyaml.Yaml;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Parses cost-model.yaml (a flat list of per-(provider, model)
 * prices) into domain types. Pure function over a YAML string, no file
 * I/O, mirroring RoutingYamlParser's shape in gateway-router.
 */
public class CostModelYamlParser {

    /** The prices that can be used. An entry with a missing or negative price is left out, so its model has no price. */
    public Map<String, ModelPricing> parse(String yamlText) {
        return read(yamlText).usablePrices();
    }

    @SuppressWarnings("unchecked")
    PriceList read(String yamlText) {
        Yaml yaml = new Yaml();
        Map<String, Object> root = yaml.load(yamlText);
        if (root == null) {
            return PriceList.EMPTY;
        }
        Map<String, PriceList.Entry> entries = new LinkedHashMap<>();
        for (Map<String, Object> raw : (List<Map<String, Object>>) root.getOrDefault("models", List.of())) {
            PriceList.Entry entry = entry(raw);
            entries.put(PriceList.key(entry.provider(), entry.model()), entry);
        }
        return new PriceList(entries);
    }

    private static PriceList.Entry entry(Map<String, Object> raw) {
        String provider = (String) raw.get("provider");
        String model = (String) raw.get("model");
        var pricing = new ModelPricing(provider, model,
                decimal(raw, "inputPricePerMillion"), decimal(raw, "outputPricePerMillion"),
                decimal(raw, "cacheWritePricePerMillion"), decimal(raw, "cacheReadPricePerMillion"),
                decimal(raw, "batchDiscount"));
        List<String> problems = Stream.of(
                        missing(raw, "inputPricePerMillion"), missing(raw, "outputPricePerMillion"),
                        negative(raw, "inputPricePerMillion"), negative(raw, "outputPricePerMillion"),
                        negative(raw, "cacheWritePricePerMillion"), negative(raw, "cacheReadPricePerMillion"))
                .filter(Objects::nonNull)
                .toList();
        return new PriceList.Entry(provider, model, pricing, problems);
    }

    private static String missing(Map<String, Object> raw, String price) {
        return raw.get(price) == null ? price + " is missing" : null;
    }

    private static String negative(Map<String, Object> raw, String price) {
        BigDecimal value = decimal(raw, price);
        return value != null && value.signum() < 0 ? price + " is negative" : null;
    }

    private static BigDecimal decimal(Map<String, Object> raw, String field) {
        Object value = raw.get(field);
        return value == null ? null : new BigDecimal(value.toString());
    }
}
