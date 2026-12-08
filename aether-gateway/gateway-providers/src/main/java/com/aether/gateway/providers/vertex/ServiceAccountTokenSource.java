package com.aether.gateway.providers.vertex;

import com.aether.gateway.providers.cloudauth.Expiring;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public final class ServiceAccountTokenSource implements AccessTokens {

    private static final String SCOPE = "https://www.googleapis.com/auth/cloud-platform";
    private static final String GRANT_TYPE = "urn:ietf:params:oauth:grant-type:jwt-bearer";
    private static final Duration ASSERTION_LIFETIME = Duration.ofHours(1);
    private static final Duration REFRESH_MARGIN = Duration.ofSeconds(60);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

    private record CachedToken(String value, Instant refreshAt) {
    }

    private final ServiceAccountKey key;
    private final Clock clock;
    private final RestClient restClient;
    private final AtomicReference<CachedToken> cached = new AtomicReference<>();

    public ServiceAccountTokenSource(ServiceAccountKey key, Clock clock, RestClient.Builder restBuilder) {
        this.key = key;
        this.clock = clock;
        this.restClient = restBuilder.build();
    }

    @Override
    public String accessToken() {
        CachedToken current = cached.get();
        Instant now = clock.instant();
        if (current != null && now.isBefore(current.refreshAt())) {
            return current.value();
        }
        CachedToken fresh = mint(now);
        cached.set(fresh);
        return fresh.value();
    }

    private CachedToken mint(Instant now) {
        Expiring<String> token = exchange(restClient, key, now);
        return new CachedToken(token.value(), token.expiresAt().minus(REFRESH_MARGIN));
    }

    static Expiring<String> exchange(RestClient restClient, ServiceAccountKey key, Instant now) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", GRANT_TYPE);
        form.add("assertion", assertion(key, now));
        return OAuthTokens.postForm(restClient, key.tokenUri(), form, now);
    }

    static String assertion(ServiceAccountKey key, Instant now) {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "RS256");
        header.put("typ", "JWT");
        if (key.privateKeyId() != null) {
            header.put("kid", key.privateKeyId());
        }
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", key.clientEmail());
        claims.put("scope", SCOPE);
        claims.put("aud", key.tokenUri());
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", now.plus(ASSERTION_LIFETIME).getEpochSecond());
        String signingInput = encode(header) + "." + encode(claims);
        return signingInput + "." + BASE64URL.encodeToString(sign(key, signingInput));
    }

    private static String encode(Map<String, Object> json) {
        return BASE64URL.encodeToString(JSON.writeValueAsBytes(json));
    }

    private static byte[] sign(ServiceAccountKey key, String signingInput) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(key.privateKey());
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot sign service account assertion", e);
        }
    }
}
