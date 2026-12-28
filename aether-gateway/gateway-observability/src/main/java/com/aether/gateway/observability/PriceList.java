package com.aether.gateway.observability;

import com.aether.gateway.core.domain.ModelPricing;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The entries of a cost-model.yaml: the prices that can be used, and the
 * entries that cannot because a price is missing or negative. An entry for
 * a provider name decides for that provider, usable or not; the entry for
 * any provider ({@code "*"}) counts only when there is none.
 */
record PriceList(Map<String, Entry> entries) {

    private static final String ANY_PROVIDER = "*";

    /** {@code problems} says what is wrong with each price of the entry; empty for an entry that can be used. */
    record Entry(String provider, String model, ModelPricing pricing, List<String> problems) {

        boolean usable() {
            return problems.isEmpty();
        }

        /** What prices a call without output; empty when the input price itself is missing or negative. */
        Optional<ModelPricing> inputOnly() {
            return usable() ? Optional.of(pricing) : Optional.ofNullable(pricing.inputPricePerMillion())
                    .filter(price -> price.signum() >= 0)
                    .map(price -> new ModelPricing(provider, model, price, BigDecimal.ZERO));
        }
    }

    static final PriceList EMPTY = new PriceList(Map.of());

    static String key(String provider, String model) {
        return provider + ":" + model;
    }

    Optional<ModelPricing> pricingFor(String provider, String model) {
        return entryFor(provider, model).filter(Entry::usable).map(Entry::pricing);
    }

    Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
        return entryFor(provider, model).flatMap(Entry::inputOnly);
    }

    boolean hasUnusableEntryFor(String provider, String model) {
        return entryFor(provider, model).filter(entry -> !entry.usable()).isPresent();
    }

    List<Entry> unusable() {
        return entries.values().stream().filter(entry -> !entry.usable()).toList();
    }

    Map<String, ModelPricing> usablePrices() {
        return entries.entrySet().stream()
                .filter(entry -> entry.getValue().usable())
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().pricing(), (first, second) -> second, LinkedHashMap::new));
    }

    private Optional<Entry> entryFor(String provider, String model) {
        return Optional.ofNullable(entries.get(key(provider, model)))
                .or(() -> Optional.ofNullable(entries.get(key(ANY_PROVIDER, model))));
    }
}
