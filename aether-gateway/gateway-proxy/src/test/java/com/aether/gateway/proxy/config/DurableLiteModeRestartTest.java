package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.AetherGatewayApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class DurableLiteModeRestartTest {

    private static final String ADMIN_KEY = "durable-test-admin-key";
    private static final String CHAT = "{\"model\":\"echo\",\"messages\":[{\"role\":\"user\",\"content\":\"remember me\"}]}";
    private static final Pattern RAW_KEY = Pattern.compile("\"raw_key\"\\s*:\\s*\"([^\"]+)\"");

    private final HttpClient http = HttpClient.newHttpClient();

    private record Gateway(ConfigurableApplicationContext context, String baseUrl) implements AutoCloseable {
        @Override
        public void close() {
            context.close();
        }
    }

    private static Gateway start(Path dataDir) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(AetherGatewayApplication.class)
                .profiles("lite")
                .run(
                        "--server.port=0",
                        "--aether.routing.config-path=src/test/resources/lite-routing.yaml",
                        "--aether.cost-model.config-path=../cost-model.yaml",
                        "--aether.admin.api-key=" + ADMIN_KEY,
                        "--aether.lite.data-dir=" + dataDir);
        return new Gateway(context, "http://localhost:" + context.getEnvironment().getProperty("local.server.port"));
    }

    @Test
    void keysPromptsCacheAndRequestLogSurviveARestart(@TempDir Path dataDir) throws Exception {
        String rawKey;
        try (Gateway first = start(dataDir)) {
            HttpResponse<String> created = send(first, "POST", "/admin/api-keys", "{\"name\":\"durable\",\"tags\":[]}", adminAuth());
            assertThat(created.statusCode()).isEqualTo(201);
            rawKey = rawKeyFrom(created.body());
            assertThat(send(first, "POST", "/admin/prompts", "{\"name\":\"kept\"}", adminAuth()).statusCode()).isEqualTo(201);

            HttpResponse<String> miss = send(first, "POST", "/v1/chat/completions", CHAT, bearer(rawKey));
            assertThat(miss.statusCode()).isEqualTo(200);
            assertThat(miss.headers().firstValue("X-Aether-Cache")).contains("MISS");
            awaitLoggedRequests(first);
        }

        try (Gateway second = start(dataDir)) {
            HttpResponse<String> hit = send(second, "POST", "/v1/chat/completions", CHAT, bearer(rawKey));
            assertThat(hit.statusCode()).isEqualTo(200);
            assertThat(hit.headers().firstValue("X-Aether-Cache")).contains("EXACT_HIT");

            assertThat(send(second, "GET", "/admin/api-keys", null, adminAuth()).body()).contains("\"durable\"");
            HttpResponse<String> version = send(second, "POST", "/admin/prompts/kept/versions",
                    "{\"template\":[{\"role\":\"user\",\"content\":\"hi\"}],\"variables\":[]}", adminAuth());
            assertThat(version.statusCode()).isBetween(200, 201);
            assertThat(send(second, "GET", "/admin/requests?limit=50", null, adminAuth()).body()).contains("MISS");
        }
    }

    private void awaitLoggedRequests(Gateway gateway) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!send(gateway, "GET", "/admin/requests?limit=50", null, adminAuth()).body().contains("MISS")) {
            assertThat(System.nanoTime()).as("the request was never logged").isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    private static String rawKeyFrom(String body) {
        Matcher matcher = RAW_KEY.matcher(body);
        assertThat(matcher.find()).as("raw_key in %s", body).isTrue();
        return matcher.group(1);
    }

    private static String[] adminAuth() {
        return new String[] {"X-Aether-Admin-Key", ADMIN_KEY};
    }

    private static String[] bearer(String rawKey) {
        return new String[] {"Authorization", "Bearer " + rawKey};
    }

    private HttpResponse<String> send(Gateway gateway, String method, String path, String body, String[] header) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(gateway.baseUrl() + path))
                .header(header[0], header[1])
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
