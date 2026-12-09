package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;

import java.util.function.Predicate;

/**
 * Issue #108: whether a key gets signed receipts, the key ring that signs
 * them, and whether a non-streamed body also carries the receipt (it is
 * always in the {@code X-Aether-Receipt} header). {@link #OFF} (the
 * default) issues none.
 */
public record ReceiptIssuer(ReceiptKeyRing keyRing, Predicate<String> enabledForKey, boolean inBody) {

    public static final ReceiptIssuer OFF = new ReceiptIssuer(null, keyId -> false);

    public ReceiptIssuer(ReceiptKeyRing keyRing, Predicate<String> enabledForKey) {
        this(keyRing, enabledForKey, false);
    }

    public boolean issuesFor(String keyId) {
        return keyRing != null && enabledForKey.test(keyId);
    }
}
