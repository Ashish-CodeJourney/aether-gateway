package com.aether.gateway.core.domain.receipt;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptSavingsLedgerTest {

    private static Receipt receipt(String cost, String withoutGateway, long tokensSaved) {
        return new Receipt("rcpt_1", new BigDecimal(cost), new BigDecimal(withoutGateway), tokensSaved,
                new BigDecimal(withoutGateway).subtract(new BigDecimal(cost)), "m", "m", "m", null, null, "miss", false, List.of());
    }

    @Test
    void totalsEveryIssuedReceiptPerKey() {
        var ledger = new ReceiptSavingsLedger();
        ledger.record("key-b", receipt("0.002", "0.02", 0));
        ledger.record("key-a", receipt("0", "0.02", 1500));
        ledger.record("key-b", receipt("0.01", "0.01", 25));

        assertThat(ledger.snapshot()).containsExactly(
                new ReceiptSavingsLedger.KeySavings("key-a", 1, new BigDecimal("0"), new BigDecimal("0.02"), new BigDecimal("0.02"), 1500),
                new ReceiptSavingsLedger.KeySavings("key-b", 2, new BigDecimal("0.012"), new BigDecimal("0.03"), new BigDecimal("0.018"), 25));
    }

    @Test
    void isEmptyBeforeAnyReceipt() {
        assertThat(new ReceiptSavingsLedger().snapshot()).isEmpty();
    }
}
