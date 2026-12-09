package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;
import com.aether.gateway.proxy.web.ReceiptIssuer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Issue #108: {@code aether.receipts.enabled} turns signed receipts on for
 * every key (default off); {@code aether.receipts.keys.<key-id>} overrides it
 * for one key. {@code aether.receipts.signing-keys.<id>} holds Ed25519 key
 * pairs ({@code <pkcs8-base64>.<x509-base64>}) and
 * {@code aether.receipts.active-key-id} names the one that signs; the others
 * stay published so receipts they signed remain verifiable.
 * {@code aether.receipts.in-body} also puts a non-streamed response's receipt in
 * its body as {@code aether.receipt}. With receipts on
 * and no keys configured, an ephemeral key is generated at startup.
 */
@Configuration(proxyBeanMethods = false)
public class ReceiptConfig {

    private static final Logger log = LoggerFactory.getLogger(ReceiptConfig.class);

    @Bean
    public ReceiptIssuer receiptIssuer(Environment environment) {
        Binder binder = Binder.get(environment);
        boolean enabledByDefault = binder.bind("aether.receipts.enabled", Boolean.class).orElse(false);
        Map<String, Boolean> perKey = binder.bind("aether.receipts.keys", Bindable.mapOf(String.class, String.class))
                .orElse(Map.of())
                .entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> Boolean.parseBoolean(entry.getValue().trim())));
        if (!enabledByDefault && !perKey.containsValue(true)) {
            return ReceiptIssuer.OFF;
        }
        Map<String, String> signingKeys = binder.bind("aether.receipts.signing-keys", Bindable.mapOf(String.class, String.class))
                .orElse(Map.of());
        ReceiptKeyRing ring = signingKeys.isEmpty() ? ephemeralRing() : ReceiptKeyRing.fromEncoded(
                new java.util.TreeMap<>(signingKeys),
                binder.bind("aether.receipts.active-key-id", String.class)
                        .orElseThrow(() -> new IllegalStateException("aether.receipts.active-key-id is required when signing keys are configured")));
        boolean inBody = binder.bind("aether.receipts.in-body", Boolean.class).orElse(false);
        return new ReceiptIssuer(ring, keyId -> perKey.getOrDefault(keyId, enabledByDefault), inBody);
    }

    private static ReceiptKeyRing ephemeralRing() {
        String keyId = "ephemeral-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        log.warn("Receipts are on but no aether.receipts.signing-keys are configured; signing with ephemeral key {}. "
                + "Receipts it signs cannot be verified after a restart.", keyId);
        return ReceiptKeyRing.generate(keyId);
    }
}
