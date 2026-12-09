package com.aether.gateway.core.domain.tiering;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Issue #28: what a tiered request saved against always using the strong
 * tier. Only a request served by the cheap tier saves anything; the figure
 * is never negative, and is zero when the strong tier has no price.
 */
public final class TierSavings {

    private TierSavings() {
    }

    public static BigDecimal estimate(TierDecision decision, BigDecimal actualCostUsd, Optional<BigDecimal> strongCostUsd) {
        if (decision.effective() != Tier.CHEAP) {
            return BigDecimal.ZERO;
        }
        return strongCostUsd.map(strong -> strong.subtract(actualCostUsd).max(BigDecimal.ZERO)).orElse(BigDecimal.ZERO);
    }
}
