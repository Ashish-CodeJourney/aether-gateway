package com.aether.gateway.providers.vertex;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

final class ServiceAccountFixtures {

    static final KeyPair KEY_PAIR = generate();

    private ServiceAccountFixtures() {
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String pem() {
        String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(KEY_PAIR.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    static String json(String tokenUri) {
        return """
                {
                  "type": "service_account",
                  "project_id": "acme-prod",
                  "private_key_id": "key-123",
                  "private_key": "%s",
                  "client_email": "gateway@acme-prod.iam.gserviceaccount.com",
                  "token_uri": "%s"
                }
                """.formatted(pem().replace("\n", "\\n"), tokenUri);
    }
}
