package com.aether.gateway.providers.vertex;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

public record ServiceAccountKey(String clientEmail, String privateKeyId, PrivateKey privateKey, String tokenUri) {

    private static final String GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static ServiceAccountKey fromEnvValue(String jsonOrPath) {
        if (jsonOrPath.strip().startsWith("{")) {
            return parse(jsonOrPath);
        }
        try {
            return parse(Files.readString(Path.of(jsonOrPath.strip())));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read service account key file", e);
        }
    }

    public static ServiceAccountKey parse(String json) {
        JsonNode node = JSON.readTree(json);
        return new ServiceAccountKey(
                node.path("client_email").asString(),
                node.path("private_key_id").asString(null),
                privateKey(node.path("private_key").asString()),
                node.hasNonNull("token_uri") ? node.get("token_uri").asString() : GOOGLE_TOKEN_URI);
    }

    private static PrivateKey privateKey(String pem) {
        String base64 = pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Service account private_key is not a PKCS#8 RSA key", e);
        }
    }

    @Override
    public String toString() {
        return "ServiceAccountKey[clientEmail=" + clientEmail + ", privateKeyId=" + privateKeyId + ", tokenUri=" + tokenUri + "]";
    }
}
