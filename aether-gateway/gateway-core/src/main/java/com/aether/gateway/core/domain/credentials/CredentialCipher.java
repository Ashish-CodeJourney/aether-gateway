package com.aether.gateway.core.domain.credentials;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Issue #115: AES-256-GCM with a fresh random 96-bit nonce per write. The
 * credential name is the associated data, so a ciphertext copied onto
 * another row fails to open. New writes always use {@code current};
 * {@code retired} keys only decrypt, which is what lets a master-key
 * rotation re-encrypt rows in place.
 */
public final class CredentialCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final MasterKey current;
    private final Map<String, MasterKey> keys;
    private final SecureRandom random = new SecureRandom();

    public CredentialCipher(MasterKey current, List<MasterKey> retired) {
        this.current = current;
        Map<String, MasterKey> byId = new LinkedHashMap<>();
        retired.forEach(k -> byId.put(k.id(), k));
        byId.put(current.id(), current);
        this.keys = Map.copyOf(byId);
    }

    public EncryptedSecret encrypt(String name, String plaintext) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, current.secretKey(), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder base64 = Base64.getEncoder();
            return new EncryptedSecret(current.id(), base64.encodeToString(nonce), base64.encodeToString(sealed));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-256-GCM is unavailable in this JVM", e);
        }
    }

    public String decrypt(String name, EncryptedSecret secret) {
        MasterKey key = keys.get(secret.keyId());
        if (key == null) {
            throw new CredentialDecryptionException("Credential '" + name + "' is sealed under unknown master key '"
                    + secret.keyId() + "'; list it in AETHER_CREDENTIALS_RETIRED_MASTER_KEYS");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            Base64.Decoder base64 = Base64.getDecoder();
            cipher.init(Cipher.DECRYPT_MODE, key.secretKey(), new GCMParameterSpec(TAG_BITS, base64.decode(secret.nonce())));
            cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(base64.decode(secret.ciphertext())), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new CredentialDecryptionException("Credential '" + name + "' failed to decrypt under master key '"
                    + secret.keyId() + "'");
        }
    }

    public boolean isCurrent(EncryptedSecret secret) {
        return current.id().equals(secret.keyId());
    }
}
