package com.aether.gateway.core.domain.receipt;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptSigningTest {

    private static Receipt receipt() {
        return new Receipt("rcpt_1", new BigDecimal("0.0010"), new BigDecimal("0.0040"), 0, new BigDecimal("0.0030"),
                "smart", "small-model", "smart", "cheap", null, "miss", false, List.of("tier"));
    }

    private static Receipt with(Receipt r, int field) {
        return new Receipt(
                field == 0 ? "rcpt_2" : r.receiptId(),
                field == 1 ? BigDecimal.ZERO : r.costUsd(),
                field == 2 ? BigDecimal.ONE : r.costWithoutGatewayUsd(),
                field == 3 ? 9 : r.tokensSaved(),
                field == 4 ? BigDecimal.ONE : r.costSavedUsd(),
                field == 5 ? "x" : r.requestedModel(),
                field == 6 ? "x" : r.servedModel(),
                field == 7 ? "x" : r.routeAlias(),
                field == 8 ? "strong" : r.tier(),
                field == 9 ? "b" : r.abArm(),
                field == 10 ? "exact" : r.cache(),
                field == 11 ? !r.fallbackUsed() : r.fallbackUsed(),
                field == 12 ? List.of() : r.optimizationsApplied());
    }

    @Test
    void canonicalJsonHasSortedKeysAndNoWhitespace() {
        assertThat(receipt().canonicalJson()).isEqualTo(
                "{\"ab_arm\":null,\"cache\":\"miss\",\"cost_saved_usd\":\"0.0030\",\"cost_usd\":\"0.0010\","
                        + "\"cost_without_gateway_usd\":\"0.0040\",\"fallback_used\":false,"
                        + "\"optimizations_applied\":[\"tier\"],\"receipt_id\":\"rcpt_1\",\"requested_model\":\"smart\","
                        + "\"route_alias\":\"smart\",\"served_model\":\"small-model\",\"tier\":\"cheap\",\"tokens_saved\":0}");
    }

    @Test
    void canonicalJsonEscapesStrings() {
        Receipt quoted = new Receipt("a\"b\\c\n", BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO,
                "m", "m", "m", null, null, "miss", false, List.of());
        assertThat(quoted.canonicalJson()).contains("\"receipt_id\":\"a\\\"b\\\\c\\n\"");
    }

    @Test
    void aSignedReceiptVerifiesAgainstThePublishedKey() {
        ReceiptKeyRing ring = ReceiptKeyRing.generate("k1");
        SignedReceipt signed = ring.sign(receipt());

        assertThat(signed.signingKeyId()).isEqualTo("k1");
        assertThat(ring.verify(signed)).isTrue();
    }

    @Test
    void changingAnyFieldMakesVerificationFail() {
        ReceiptKeyRing ring = ReceiptKeyRing.generate("k1");
        SignedReceipt signed = ring.sign(receipt());

        for (int field = 0; field <= 12; field++) {
            Receipt changed = with(signed.receipt(), field);
            assertThat(ring.verify(new SignedReceipt(changed, signed.signingKeyId(), signed.signature())))
                    .as("field %d", field)
                    .isFalse();
        }
    }

    @Test
    void rotatingTheKeyKeepsOldReceiptsVerifiable() {
        ReceiptKeyRing before = ReceiptKeyRing.generate("k1");
        SignedReceipt old = before.sign(receipt());

        ReceiptKeyRing after = before.rotateTo(ReceiptKeyRing.generate("k2"));
        SignedReceipt fresh = after.sign(receipt());

        assertThat(fresh.signingKeyId()).isEqualTo("k2");
        assertThat(after.verify(old)).isTrue();
        assertThat(after.verify(fresh)).isTrue();
        assertThat(after.publicKeys()).containsOnlyKeys("k1", "k2");
    }

    @Test
    void aReceiptSignedByAnUnknownKeyDoesNotVerify() {
        SignedReceipt foreign = ReceiptKeyRing.generate("k1").sign(receipt());
        assertThat(ReceiptKeyRing.generate("k1").verify(foreign)).isFalse();
    }

    @Test
    void keysRoundTripThroughTheirEncodedForm() {
        ReceiptKeyRing ring = ReceiptKeyRing.generate("k1");
        Map<String, String> privateKeys = ring.encodedPrivateKeys();
        ReceiptKeyRing reloaded = ReceiptKeyRing.fromEncoded(privateKeys, "k1");

        assertThat(reloaded.verify(ring.sign(receipt()))).isTrue();
        assertThat(ReceiptKeyRing.verify(ring.sign(receipt()), ring.publicKeys().get("k1"))).isTrue();
    }

    @Test
    void signedJsonCarriesTheReceiptSignatureAndKeyId() {
        SignedReceipt signed = ReceiptKeyRing.generate("k1").sign(receipt());
        assertThat(signed.toJson())
                .startsWith("{\"ab_arm\":null,")
                .contains("\"signature\":\"" + signed.signature() + "\"")
                .contains("\"signing_key_id\":\"k1\"");
    }

    @Test
    void optimizationsAreRecordedOnceInSortedOrder() {
        OptimizationsApplied applied = new OptimizationsApplied();
        applied.record("tier");
        applied.record("cache");
        applied.record("tier");
        assertThat(applied.names()).containsExactly("cache", "tier");
    }
}
