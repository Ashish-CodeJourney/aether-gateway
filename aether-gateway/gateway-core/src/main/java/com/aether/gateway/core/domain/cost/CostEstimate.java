package com.aether.gateway.core.domain.cost;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Optional;

/**
 * What an answer is estimated to have cost, in US dollars: list price
 * times the tokens the provider reported. It is an estimate of the
 * provider's bill, not the bill.
 *
 * <p>A cost that is not known is its own case, never zero. Use
 * {@link #amountUsd()} when only the number matters, or a {@code switch}
 * when the reason does.
 */
public sealed interface CostEstimate {

    /** The amount in US dollars; zero for a cache hit, empty when it is not known. */
    Optional<BigDecimal> amountUsd();

    /** Both costs together. The total of a known and an unknown cost is unknown. */
    default CostEstimate plus(CostEstimate other) {
        if (this instanceof Unknown) {
            return this;
        }
        if (other instanceof Unknown || this instanceof CacheHit) {
            return other;
        }
        if (other instanceof CacheHit) {
            return this;
        }
        return new Estimated(((Estimated) this).usd().add(((Estimated) other).usd()));
    }

    /** The total of these costs, for an answer that took several calls; unknown as soon as one of them is, zero when there are none. */
    static CostEstimate total(Collection<CostEstimate> costs) {
        return costs.stream().reduce(CostEstimate::plus).orElseGet(() -> new Estimated(BigDecimal.ZERO));
    }

    /** The answer was priced; zero only if its model's price is zero. */
    record Estimated(BigDecimal usd) implements CostEstimate {
        @Override
        public Optional<BigDecimal> amountUsd() {
            return Optional.of(usd);
        }
    }

    /** The answer came from a cache: no provider was called, so it cost nothing. */
    record CacheHit() implements CostEstimate {
        @Override
        public Optional<BigDecimal> amountUsd() {
            return Optional.of(BigDecimal.ZERO);
        }
    }

    /**
     * The answer cost something, but how much is not known.
     *
     * @param reason why, in words for a log: no price for the model, or no usage reported by the provider
     */
    record Unknown(String reason) implements CostEstimate {
        @Override
        public Optional<BigDecimal> amountUsd() {
            return Optional.empty();
        }
    }
}
