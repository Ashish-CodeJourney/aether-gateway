package com.aether.gateway.core.domain.tiering;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TierSavingsTest {

    private static TierDecision servedBy(Tier effective) {
        return new TierDecision(Tier.CHEAP, effective, "smart-" + effective.label(), TierDecision.Source.CLASSIFIER);
    }

    @Test
    void aCheapTierRequestSavesWhatTheStrongTierWouldHaveCostMinusWhatItCost() {
        BigDecimal saved = TierSavings.estimate(servedBy(Tier.CHEAP), new BigDecimal("0.002"), Optional.of(new BigDecimal("0.030")));

        assertThat(saved).isEqualByComparingTo("0.028");
    }

    @Test
    void aStrongTierRequestSavesNothing() {
        assertThat(TierSavings.estimate(servedBy(Tier.STRONG), new BigDecimal("0.030"), Optional.of(new BigDecimal("0.030"))))
                .isEqualByComparingTo("0");
    }

    @Test
    void anUnpricedStrongTierGivesNoEstimate() {
        assertThat(TierSavings.estimate(servedBy(Tier.CHEAP), new BigDecimal("0.002"), Optional.empty()))
                .isEqualByComparingTo("0");
    }

    @Test
    void aCheapTierThatCostMoreThanTheStrongTierIsNeverNegativeSavings() {
        assertThat(TierSavings.estimate(servedBy(Tier.CHEAP), new BigDecimal("0.05"), Optional.of(new BigDecimal("0.01"))))
                .isEqualByComparingTo("0");
    }
}
