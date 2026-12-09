package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.receipt.Receipt;
import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;
import com.aether.gateway.core.domain.receipt.SignedReceipt;
import com.aether.gateway.proxy.config.ReceiptConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptKeysTest {

    private static Receipt receipt() {
        return new Receipt("rcpt_1", BigDecimal.ZERO, BigDecimal.ONE, 10, BigDecimal.ONE,
                "m", "m", "m", null, null, "exact", false, List.of("cache"));
    }

    private static MockEnvironment withKeys(ReceiptKeyRing ring, String active) {
        MockEnvironment environment = new MockEnvironment();
        ring.encodedKeyPairs().forEach((id, pair) -> environment.setProperty("aether.receipts.signing-keys." + id, pair));
        environment.setProperty("aether.receipts.active-key-id", active);
        return environment;
    }

    @Test
    void receiptsAreOffUnlessEnabled() {
        ReceiptIssuer issuer = new ReceiptConfig().receiptIssuer(new MockEnvironment());
        assertThat(issuer.issuesFor("key-1")).isFalse();
    }

    @Test
    void enablingGatewayWideIssuesForEveryKeyUnlessAKeyOptsOut() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("aether.receipts.enabled", "true")
                .withProperty("aether.receipts.keys.key-2", "false");
        ReceiptIssuer issuer = new ReceiptConfig().receiptIssuer(environment);

        assertThat(issuer.issuesFor("key-1")).isTrue();
        assertThat(issuer.issuesFor("key-2")).isFalse();
    }

    @Test
    void theReceiptStaysOutOfTheBodyUnlessConfigured() {
        MockEnvironment enabled = new MockEnvironment().withProperty("aether.receipts.enabled", "true");

        assertThat(new ReceiptConfig().receiptIssuer(enabled).inBody()).isFalse();
        assertThat(new ReceiptConfig().receiptIssuer(enabled.withProperty("aether.receipts.in-body", "true")).inBody()).isTrue();
    }

    @Test
    void aSingleKeyCanOptInWhileTheGatewayDefaultIsOff() {
        ReceiptIssuer issuer = new ReceiptConfig().receiptIssuer(new MockEnvironment().withProperty("aether.receipts.keys.key-1", "true"));

        assertThat(issuer.issuesFor("key-1")).isTrue();
        assertThat(issuer.issuesFor("key-2")).isFalse();
    }

    @Test
    void configuredKeysSignWithTheActiveKeyAndKeepRetiredKeysForVerification() {
        ReceiptKeyRing rotated = ReceiptKeyRing.generate("2026-01").rotateTo(ReceiptKeyRing.generate("2026-06"));
        ReceiptIssuer issuer = new ReceiptConfig().receiptIssuer(withKeys(rotated, "2026-06").withProperty("aether.receipts.enabled", "true"));

        SignedReceipt signed = issuer.keyRing().sign(receipt());
        assertThat(signed.signingKeyId()).isEqualTo("2026-06");
        assertThat(issuer.keyRing().publicKeys()).containsOnlyKeys("2026-01", "2026-06");
    }

    @Test
    void theWellKnownEndpointPublishesEveryPublicKeyAndMarksTheActiveOne() {
        ReceiptKeyRing rotated = ReceiptKeyRing.generate("2026-01").rotateTo(ReceiptKeyRing.generate("2026-06"));
        ReceiptIssuer issuer = new ReceiptConfig().receiptIssuer(withKeys(rotated, "2026-06").withProperty("aether.receipts.enabled", "true"));
        Map<String, String> publicKeys = rotated.publicKeys();

        WebTestClient.bindToController(new ReceiptKeysController(issuer)).build()
                .get().uri("/.well-known/aether-receipt-keys").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.keys.length()").isEqualTo(2)
                .jsonPath("$.keys[0].key_id").isEqualTo("2026-01")
                .jsonPath("$.keys[0].algorithm").isEqualTo("Ed25519")
                .jsonPath("$.keys[0].public_key").isEqualTo(publicKeys.get("2026-01"))
                .jsonPath("$.keys[0].active").isEqualTo(false)
                .jsonPath("$.keys[1].key_id").isEqualTo("2026-06")
                .jsonPath("$.keys[1].active").isEqualTo(true);
    }

    @Test
    void withReceiptsOffTheWellKnownEndpointListsNoKeys() {
        WebTestClient.bindToController(new ReceiptKeysController(ReceiptIssuer.OFF)).build()
                .get().uri("/.well-known/aether-receipt-keys").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.keys.length()").isEqualTo(0);
    }
}
