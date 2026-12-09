package com.aether.gateway.core.domain.tiering;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class TierSavingsLedgerTest {

    @Test
    void totalsEachTieredRouteSinceTheGatewayStarted() {
        var ledger = new TierSavingsLedger();

        ledger.record("smart", Tier.CHEAP, new BigDecimal("0.002"), new BigDecimal("0.028"));
        ledger.record("smart", Tier.STRONG, new BigDecimal("0.030"), BigDecimal.ZERO);
        ledger.record("other", Tier.CHEAP, new BigDecimal("0.001"), new BigDecimal("0.003"));

        assertThat(ledger.snapshot()).containsExactly(
                new TierSavingsLedger.RouteSavings("other", 1, 1, new BigDecimal("0.001"), new BigDecimal("0.003")),
                new TierSavingsLedger.RouteSavings("smart", 2, 1, new BigDecimal("0.032"), new BigDecimal("0.028")));
    }

    @Test
    void isEmptyBeforeAnyTieredRequest() {
        assertThat(new TierSavingsLedger().snapshot()).isEmpty();
    }

    @Test
    void startsFromTotalsRecordedBeforeARestartAndKeepsAddingToThem() {
        var ledger = TierSavingsLedger.startingFrom(java.util.List.of(
                new TierSavingsLedger.RouteSavings("smart", 10, 7, new BigDecimal("0.100"), new BigDecimal("0.500"))));

        ledger.record("smart", Tier.CHEAP, new BigDecimal("0.002"), new BigDecimal("0.028"));

        assertThat(ledger.snapshot()).containsExactly(
                new TierSavingsLedger.RouteSavings("smart", 11, 8, new BigDecimal("0.102"), new BigDecimal("0.528")));
    }
}
