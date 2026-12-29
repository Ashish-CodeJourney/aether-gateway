package com.aether.gateway.providers.vertex;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ServiceAccountTokenSourceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-11-30T09:00:00Z");

    private final MockWebServer tokenServer = started();

    private static MockWebServer started() {
        try {
            var server = new MockWebServer();
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void stop() throws IOException {
        tokenServer.shutdown();
    }

    private static final class MovableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(NOW);

        void advance(Duration by) {
            now.updateAndGet(current -> current.plus(by));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    private ServiceAccountKey key() {
        return ServiceAccountKey.parse(ServiceAccountFixtures.json(tokenServer.url("/token").toString()));
    }

    private static MockResponse token(String value, int expiresIn) {
        return new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"access_token\":\"" + value + "\",\"expires_in\":" + expiresIn + ",\"token_type\":\"Bearer\"}");
    }

    private static Map<String, String> form(RecordedRequest request) {
        return Arrays.stream(request.getBody().readUtf8().split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(p -> p[0], p -> URLDecoder.decode(p[1], StandardCharsets.UTF_8)));
    }

    private static JsonNode segment(String jwt, int index) {
        return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[index]));
    }

    @Test
    void parsesTheClientEmailKeyIdTokenUriAndPrivateKeyOfAServiceAccountJson() {
        var key = key();

        assertThat(key.clientEmail()).isEqualTo("gateway@acme-prod.iam.gserviceaccount.com");
        assertThat(key.privateKeyId()).isEqualTo("key-123");
        assertThat(key.tokenUri()).isEqualTo(tokenServer.url("/token").toString());
        assertThat(key.privateKey().getEncoded()).isEqualTo(ServiceAccountFixtures.KEY_PAIR.getPrivate().getEncoded());
    }

    @Test
    void defaultsTheTokenUriToGooglesWhenTheKeyOmitsIt() {
        String json = ServiceAccountFixtures.json("x").replace("\"token_uri\": \"x\"", "\"unused\": 1");

        assertThat(ServiceAccountKey.parse(json).tokenUri()).isEqualTo("https://oauth2.googleapis.com/token");
    }

    @Test
    void readsAServiceAccountKeyFromEitherInlineJsonOrAFilePath(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws IOException {
        String json = ServiceAccountFixtures.json("https://token.example/token");
        var file = java.nio.file.Files.writeString(dir.resolve("sa.json"), json);

        assertThat(ServiceAccountKey.fromEnvValue("  " + json).tokenUri()).isEqualTo("https://token.example/token");
        assertThat(ServiceAccountKey.fromEnvValue(file + "\n").tokenUri()).isEqualTo("https://token.example/token");
    }

    @Test
    void neverExposesThePrivateKeyInTheKeysString() {
        assertThat(key().toString()).doesNotContain("PRIVATE").doesNotContain("RSA");
    }

    @Test
    void signsAnRs256AssertionForTheCloudPlatformScopeAddressedToTheTokenUri() throws Exception {
        String jwt = ServiceAccountTokenSource.assertion(key(), NOW);

        JsonNode header = segment(jwt, 0);
        assertThat(header.get("alg").asString()).isEqualTo("RS256");
        assertThat(header.get("typ").asString()).isEqualTo("JWT");
        assertThat(header.get("kid").asString()).isEqualTo("key-123");
        JsonNode claims = segment(jwt, 1);
        assertThat(claims.get("iss").asString()).isEqualTo("gateway@acme-prod.iam.gserviceaccount.com");
        assertThat(claims.get("scope").asString()).isEqualTo("https://www.googleapis.com/auth/cloud-platform");
        assertThat(claims.get("aud").asString()).isEqualTo(tokenServer.url("/token").toString());
        assertThat(claims.get("iat").asLong()).isEqualTo(NOW.getEpochSecond());
        assertThat(claims.get("exp").asLong()).isEqualTo(NOW.getEpochSecond() + 3600);

        String[] parts = jwt.split("\\.");
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(ServiceAccountFixtures.KEY_PAIR.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
        assertThat(jwt).doesNotContain("=");
    }

    @Test
    void exchangesTheAssertionForAnAccessTokenWithTheJwtBearerGrant() throws InterruptedException {
        tokenServer.enqueue(token("ya29.first", 3599));
        var source = new ServiceAccountTokenSource(key(), Clock.fixed(NOW, ZoneOffset.UTC), RestClient.builder());

        assertThat(source.accessToken()).isEqualTo("ya29.first");

        RecordedRequest recorded = tokenServer.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getMethod()).isEqualTo("POST");
        assertThat(recorded.getPath()).isEqualTo("/token");
        assertThat(recorded.getHeader("Content-Type")).startsWith("application/x-www-form-urlencoded");
        Map<String, String> form = form(recorded);
        assertThat(form).containsEntry("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer");
        assertThat(form.get("assertion")).isEqualTo(ServiceAccountTokenSource.assertion(key(), NOW));
    }

    @Test
    void reusesACachedTokenUntilAMinuteBeforeItExpires() {
        tokenServer.enqueue(token("ya29.first", 3600));
        tokenServer.enqueue(token("ya29.second", 3600));
        var clock = new MovableClock();
        var source = new ServiceAccountTokenSource(key(), clock, RestClient.builder());

        assertThat(source.accessToken()).isEqualTo("ya29.first");
        clock.advance(Duration.ofSeconds(3539));
        assertThat(source.accessToken()).isEqualTo("ya29.first");
        assertThat(tokenServer.getRequestCount()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        assertThat(source.accessToken()).isEqualTo("ya29.second");
        assertThat(tokenServer.getRequestCount()).isEqualTo(2);
    }

    @Test
    void propagatesARejectedTokenRequestWithItsStatus() {
        tokenServer.enqueue(new MockResponse().setResponseCode(400).setBody("{\"error\":\"invalid_grant\"}"));
        var source = new ServiceAccountTokenSource(key(), Clock.fixed(NOW, ZoneOffset.UTC), RestClient.builder());

        assertThatThrownBy(source::accessToken)
                .isInstanceOf(HttpStatusCodeException.class)
                .satisfies(e -> assertThat(((HttpStatusCodeException) e).getStatusCode().value()).isEqualTo(400));
    }

    /** The token endpoint answers once every caller has asked, so all of them are in need of the same exchange. */
    @Test
    void callersThatNeedATokenAtTheSameTimeShareOneExchangeAndItsFailure() throws Exception {
        CountDownLatch answer = new CountDownLatch(1);
        tokenServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                answer.await(30, TimeUnit.SECONDS);
                return new MockResponse().setResponseCode(503);
            }
        });
        var source = new ServiceAccountTokenSource(key(), Clock.fixed(NOW, ZoneOffset.UTC), RestClient.builder());
        List<CompletableFuture<String>> callers = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            CompletableFuture<String> token = new CompletableFuture<>();
            callers.add(token);
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    token.complete(source.accessToken());
                } catch (RuntimeException failure) {
                    token.completeExceptionally(failure);
                }
            }));
        }
        assertThat(tokenServer.takeRequest(10, TimeUnit.SECONDS)).isNotNull();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!threads.stream().allMatch(thread -> thread.getState() == Thread.State.WAITING) && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }

        answer.countDown();

        assertThat(callers).allSatisfy(caller -> assertThatThrownBy(() -> caller.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(HttpStatusCodeException.class));
        assertThat(tokenServer.getRequestCount()).isEqualTo(1);
    }
}
