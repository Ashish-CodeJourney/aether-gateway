package com.aether.gateway.core.domain.credentials;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;

/** Issue #115: a 256-bit AES master key and the id stored alongside everything sealed with it. */
public final class MasterKey {

    private static final int KEY_BYTES = 32;

    private final String id;
    private final SecretKey key;

    private MasterKey(String id, SecretKey key) {
        this.id = id;
        this.key = key;
    }

    public static MasterKey fromBase64(String id, String base64) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("A master key needs a non-blank id");
        }
        byte[] material;
        try {
            material = Base64.getDecoder().decode(base64 == null ? "" : base64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Master key '" + id + "' is not valid Base64");
        }
        if (material.length != KEY_BYTES) {
            throw new IllegalArgumentException("Master key '" + id + "' must decode to 32 bytes (AES-256)");
        }
        return new MasterKey(id, new SecretKeySpec(material, "AES"));
    }

    public String id() {
        return id;
    }

    SecretKey secretKey() {
        return key;
    }

    @Override
    public String toString() {
        return "MasterKey[id=" + id + "]";
    }
}
