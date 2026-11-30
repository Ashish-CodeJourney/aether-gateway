package com.aether.gateway.core.domain.pii;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ChecksumsTest {

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111111", "5500000000000004", "340000000000009", "6011000000000004", "79927398713"})
    void acceptsDigitStringsThatPassLuhn(String digits) {
        assertThat(Checksums.passesLuhn(digits)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111112", "1234567812345678", "79927398710", "79927398714", "5500000000000005"})
    void rejectsDigitStringsThatFailLuhn(String digits) {
        assertThat(Checksums.passesLuhn(digits)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GB82WEST12345698765432", "DE89370400440532013000", "FR1420041010050500013M02606", "NL91ABNA0417164300"})
    void acceptsIbansWithAValidMod97Checksum(String iban) {
        assertThat(Checksums.passesIbanMod97(iban)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GB82WEST12345698765433", "DE89370400440532013001", "GB00WEST12345698765432", "NL91ABNA041716430"})
    void rejectsIbansWithAnInvalidChecksum(String iban) {
        assertThat(Checksums.passesIbanMod97(iban)).isFalse();
    }
}
