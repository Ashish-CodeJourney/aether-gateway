package com.aether.gateway.core.domain.credentials;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MasterKeyringTest {

    private static String material(int fill) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, (byte) fill);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void noMasterKeyMeansStorageIsDisabled() {
        assertThat(MasterKeyring.cipher("", "primary", "")).isEmpty();
        assertThat(MasterKeyring.cipher(null, "primary", null)).isEmpty();
    }

    @Test
    void theConfiguredKeyIdIsStampedOnNewWrites() {
        CredentialCipher cipher = MasterKeyring.cipher(material(1), "2026-12", "").orElseThrow();

        assertThat(cipher.encrypt("n", "s").keyId()).isEqualTo("2026-12");
    }

    @Test
    void retiredKeysAreListedAsIdColonBase64AndStillDecrypt() {
        CredentialCipher old = MasterKeyring.cipher(material(1), "k1", "").orElseThrow();
        EncryptedSecret sealed = old.encrypt("n", "s");

        CredentialCipher rotated = MasterKeyring.cipher(material(2), "k2", "k1:" + material(1) + ", k0:" + material(3)).orElseThrow();

        assertThat(rotated.decrypt("n", sealed)).isEqualTo("s");
    }

    @Test
    void aMalformedRetiredEntryIsRefusedWithoutEchoingKeyMaterial() {
        assertThatThrownBy(() -> MasterKeyring.cipher(material(2), "k2", "no-colon-here"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("id:base64")
                .hasMessageNotContaining("no-colon-here");
    }

    @Test
    void theCurrentKeyCanComeFromAPluggableMasterKeySource() {
        String material = java.util.Base64.getEncoder().encodeToString(new byte[32]);
        com.aether.gateway.core.port.MasterKeySource kms = () -> java.util.Optional.of(material);
        com.aether.gateway.core.port.MasterKeySource unset = java.util.Optional::empty;

        CredentialCipher cipher = MasterKeyring.fromSource(kms, "kms-1", "").orElseThrow();

        org.assertj.core.api.Assertions.assertThat(cipher.encrypt("n", "s").keyId()).isEqualTo("kms-1");
        org.assertj.core.api.Assertions.assertThat(MasterKeyring.fromSource(unset, "kms-1", "")).isEmpty();
    }
}
