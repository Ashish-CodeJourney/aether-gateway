package com.aether.gateway.proxy.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Issue #108: the public keys that verify receipts, active and retired. */
@RestController
public class ReceiptKeysController {

    private final ReceiptIssuer receipts;

    public ReceiptKeysController(ReceiptIssuer receipts) {
        this.receipts = receipts;
    }

    @GetMapping("/.well-known/aether-receipt-keys")
    public Map<String, Object> keys() {
        if (receipts.keyRing() == null) {
            return Map.of("keys", List.of());
        }
        String active = receipts.keyRing().activeKeyId();
        List<Map<String, Object>> keys = receipts.keyRing().publicKeys().entrySet().stream()
                .map(entry -> Map.<String, Object>of(
                        "key_id", entry.getKey(),
                        "algorithm", "Ed25519",
                        "public_key", entry.getValue(),
                        "active", entry.getKey().equals(active)))
                .toList();
        return Map.of("keys", keys);
    }
}
