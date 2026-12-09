package com.aether.gateway.core.domain.receipt;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Issue #108: Ed25519 keys that sign receipts. One key is active and signs;
 * every key in the ring (active and retired) verifies, so rotating keeps old
 * receipts checkable. Public keys are X.509 SubjectPublicKeyInfo, base64.
 * A key pair's encoded form is {@code <pkcs8-base64>.<x509-base64>}.
 */
public final class ReceiptKeyRing {

    private static final String ALGORITHM = "Ed25519";

    private final Map<String, KeyPair> keys;
    private final String activeKeyId;

    private ReceiptKeyRing(Map<String, KeyPair> keys, String activeKeyId) {
        if (!keys.containsKey(activeKeyId)) {
            throw new IllegalArgumentException("Active receipt signing key '" + activeKeyId + "' is not in the key ring");
        }
        this.keys = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(keys));
        this.activeKeyId = activeKeyId;
    }

    public static ReceiptKeyRing generate(String keyId) {
        try {
            return new ReceiptKeyRing(Map.of(keyId, KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair()), keyId);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ed25519 is not available in this JVM", e);
        }
    }

    public static ReceiptKeyRing fromEncoded(Map<String, String> encodedKeyPairs, String activeKeyId) {
        Map<String, KeyPair> decoded = encodedKeyPairs.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> decodePair(e.getKey(), e.getValue()), (a, b) -> a, LinkedHashMap::new));
        return new ReceiptKeyRing(decoded, activeKeyId);
    }

    public ReceiptKeyRing rotateTo(ReceiptKeyRing next) {
        Map<String, KeyPair> merged = new LinkedHashMap<>(keys);
        merged.putAll(next.keys);
        return new ReceiptKeyRing(merged, next.activeKeyId);
    }

    public String activeKeyId() {
        return activeKeyId;
    }

    public SignedReceipt sign(Receipt receipt) {
        try {
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(keys.get(activeKeyId).getPrivate());
            signer.update(receipt.canonicalJson().getBytes(StandardCharsets.UTF_8));
            return new SignedReceipt(receipt, activeKeyId, Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign receipt", e);
        }
    }

    public boolean verify(SignedReceipt signed) {
        KeyPair pair = keys.get(signed.signingKeyId());
        return pair != null && verify(signed, pair.getPublic());
    }

    public static boolean verify(SignedReceipt signed, String publicKeyBase64) {
        try {
            return verify(signed, decodePublic(publicKeyBase64));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean verify(SignedReceipt signed, PublicKey publicKey) {
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(publicKey);
            verifier.update(signed.receipt().canonicalJson().getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getUrlDecoder().decode(signed.signature()));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    public Map<String, String> publicKeys() {
        return keys.entrySet().stream().collect(Collectors.toMap(
                Map.Entry::getKey, e -> base64(e.getValue().getPublic().getEncoded()), (a, b) -> a, LinkedHashMap::new));
    }

    public Map<String, String> encodedKeyPairs() {
        return keys.entrySet().stream().collect(Collectors.toMap(
                Map.Entry::getKey,
                e -> base64(e.getValue().getPrivate().getEncoded()) + "." + base64(e.getValue().getPublic().getEncoded()),
                (a, b) -> a, LinkedHashMap::new));
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static KeyPair decodePair(String keyId, String encoded) {
        String[] parts = encoded.trim().split("\\.");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Receipt signing key '" + keyId + "' must be <pkcs8-base64>.<x509-base64>");
        }
        try {
            KeyFactory factory = KeyFactory.getInstance(ALGORITHM);
            return new KeyPair(
                    factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(parts[1]))),
                    factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(parts[0]))));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Receipt signing key '" + keyId + "' is not a valid Ed25519 key pair", e);
        }
    }

    private static PublicKey decodePublic(String base64) {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Not an Ed25519 public key", e);
        }
    }
}
