package com.aether.gateway.core.domain.receipt;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Issue #108: running totals of every signed receipt issued, per API key,
 * since the gateway started. The figures are exactly the receipts' own, so
 * a key's total is the sum of the receipts its holder can verify.
 */
public final class ReceiptSavingsLedger {

    public record KeySavings(
            String keyId, long receipts, BigDecimal costUsd, BigDecimal costWithoutGatewayUsd, BigDecimal costSavedUsd, long tokensSaved) {

        static KeySavings of(String keyId, Receipt receipt) {
            return new KeySavings(keyId, 1, receipt.costUsd(), receipt.costWithoutGatewayUsd(), receipt.costSavedUsd(), receipt.tokensSaved());
        }

        KeySavings plus(KeySavings other) {
            return new KeySavings(keyId, receipts + other.receipts, costUsd.add(other.costUsd),
                    costWithoutGatewayUsd.add(other.costWithoutGatewayUsd), costSavedUsd.add(other.costSavedUsd),
                    tokensSaved + other.tokensSaved);
        }
    }

    private final ConcurrentMap<String, KeySavings> byKey = new ConcurrentHashMap<>();

    public void record(String keyId, Receipt receipt) {
        byKey.merge(keyId, KeySavings.of(keyId, receipt), KeySavings::plus);
    }

    public List<KeySavings> snapshot() {
        return byKey.values().stream().sorted(Comparator.comparing(KeySavings::keyId)).toList();
    }
}
