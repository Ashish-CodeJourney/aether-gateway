package com.aether.gateway.core.domain.credentials;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CredentialCipherTest {

    private static final String SECRET = "sk-live-0123456789abcdef";

    static MasterKey key(String id, int fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) fill);
        return MasterKey.fromBase64(id, Base64.getEncoder().encodeToString(bytes));
    }

    @Test
    void aSecretRoundTripsUnderTheCurrentKey() {
        CredentialCipher cipher = new CredentialCipher(key("k1", 1), List.of());

        EncryptedSecret sealed = cipher.encrypt("openai", SECRET);

        assertThat(sealed.keyId()).isEqualTo("k1");
        assertThat(cipher.decrypt("openai", sealed)).isEqualTo(SECRET);
    }

    @Test
    void theCiphertextNeverContainsThePlaintext() {
        EncryptedSecret sealed = new CredentialCipher(key("k1", 1), List.of()).encrypt("openai", SECRET);

        assertThat(sealed.toString()).doesNotContain(SECRET);
        assertThat(new String(Base64.getDecoder().decode(sealed.ciphertext()))).doesNotContain(SECRET);
    }

    @Test
    void everyWriteUsesAFreshTwelveByteNonce() {
        CredentialCipher cipher = new CredentialCipher(key("k1", 1), List.of());

        EncryptedSecret first = cipher.encrypt("openai", SECRET);
        EncryptedSecret second = cipher.encrypt("openai", SECRET);

        assertThat(Base64.getDecoder().decode(first.nonce())).hasSize(12);
        assertThat(first.nonce()).isNotEqualTo(second.nonce());
        assertThat(first.ciphertext()).isNotEqualTo(second.ciphertext());
    }

    @Test
    void aCiphertextIsBoundToItsCredentialName() {
        CredentialCipher cipher = new CredentialCipher(key("k1", 1), List.of());
        EncryptedSecret sealed = cipher.encrypt("openai", SECRET);

        assertThatThrownBy(() -> cipher.decrypt("anthropic", sealed)).isInstanceOf(CredentialDecryptionException.class);
    }

    @Test
    void aSecretSealedUnderARetiredKeyStillDecryptsAndIsReportedStale() {
        MasterKey old = key("k1", 1);
        EncryptedSecret sealed = new CredentialCipher(old, List.of()).encrypt("openai", SECRET);
        CredentialCipher rotated = new CredentialCipher(key("k2", 2), List.of(old));

        assertThat(rotated.decrypt("openai", sealed)).isEqualTo(SECRET);
        assertThat(rotated.isCurrent(sealed)).isFalse();
        assertThat(rotated.isCurrent(rotated.encrypt("openai", SECRET))).isTrue();
    }

    @Test
    void anUnknownKeyIdIsRefused() {
        EncryptedSecret sealed = new CredentialCipher(key("k1", 1), List.of()).encrypt("openai", SECRET);

        assertThatThrownBy(() -> new CredentialCipher(key("k2", 2), List.of()).decrypt("openai", sealed))
                .isInstanceOf(CredentialDecryptionException.class)
                .hasMessageContaining("k1");
    }

    @Test
    void aMasterKeyMustBe256Bits() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);

        assertThatThrownBy(() -> MasterKey.fromBase64("k1", shortKey))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    void aMasterKeyNeverPrintsItsMaterial() {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) 7);
        String material = Base64.getEncoder().encodeToString(bytes);

        assertThat(MasterKey.fromBase64("k1", material).toString()).contains("k1").doesNotContain(material);
    }
}
