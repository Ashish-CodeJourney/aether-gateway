package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;

import java.util.function.Predicate;

/**
 * Issue #108: whether a key gets signed receipts, and the key ring that
 * signs them. {@link #OFF} (the default) issues none.
 */
public record ReceiptIssuer(ReceiptKeyRing keyRing, Predicate<String> enabledForKey) {

    public static final ReceiptIssuer OFF = new ReceiptIssuer(null, keyId -> false);

    public boolean issuesFor(String keyId) {
        return keyRing != null && enabledForKey.test(keyId);
    }
}
