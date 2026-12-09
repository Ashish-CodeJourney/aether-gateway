package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/**
 * Issue #109: a key's monthly dollar budgets per end customer (the
 * {@code X-Aether-Customer-Id} header). {@code defaultMonthlyUsd} applies to
 * every customer without an override; null means customers without an
 * override are unlimited. Requests without a customer are never limited.
 */
public record CustomerBudgets(BigDecimal defaultMonthlyUsd, Map<String, BigDecimal> overrides) {

    public static final CustomerBudgets NONE = new CustomerBudgets(null, Map.of());

    public CustomerBudgets {
        overrides = overrides == null ? Map.of() : Map.copyOf(overrides);
        requireNonNegative(defaultMonthlyUsd);
        overrides.forEach((customerId, amount) -> {
            RequestAttribution.fromHeaders(customerId, null);
            requireNonNegative(amount);
        });
    }

    public Optional<BigDecimal> limitFor(String customerId) {
        if (customerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(overrides.getOrDefault(customerId, defaultMonthlyUsd));
    }

    public boolean isEmpty() {
        return defaultMonthlyUsd == null && overrides.isEmpty();
    }

    private static void requireNonNegative(BigDecimal amount) {
        if (amount != null && amount.signum() < 0) {
            throw new IllegalArgumentException("customer budgets must not be negative");
        }
    }
}
