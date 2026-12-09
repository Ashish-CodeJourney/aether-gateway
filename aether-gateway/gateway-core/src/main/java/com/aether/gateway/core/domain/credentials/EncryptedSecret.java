package com.aether.gateway.core.domain.credentials;

import java.util.Objects;

/**
 * Issue #115: an AES-256-GCM sealed provider secret. {@code nonce} and
 * {@code ciphertext} (which carries the GCM tag) are Base64; {@code keyId}
 * names the master key it was sealed under so retired keys can still open
 * it during a master-key rotation.
 */
public record EncryptedSecret(String keyId, String nonce, String ciphertext) {

    public EncryptedSecret {
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(nonce, "nonce");
        Objects.requireNonNull(ciphertext, "ciphertext");
    }
}
