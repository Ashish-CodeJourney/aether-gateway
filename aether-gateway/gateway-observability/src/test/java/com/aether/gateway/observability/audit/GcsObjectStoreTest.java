package com.aether.gateway.observability.audit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GcsObjectStoreTest {

    private static GcsObjectStore store(MockWebServer server, String token) {
        return new GcsObjectStore(new GcsObjectStore.Settings(URI.create(server.url("/").toString()), "audit-bucket"),
                () -> token, Duration.ofSeconds(5));
    }

    @Test
    void uploadsTheObjectAsAMultipartRequestWithBearerTokenAndMetadata() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
            server.start();

            store(server, "ya29.token").put("audit/gw-1/2026/12/08/10/0000000001.jsonl", "line\n".getBytes(StandardCharsets.UTF_8),
                    Map.of("sha256", "abc", "previous-sha256", "def"));

            RecordedRequest request = server.takeRequest();
            String body = request.getBody().readUtf8();
            assertThat(request.getMethod()).isEqualTo("POST");
            assertThat(request.getPath()).isEqualTo("/upload/storage/v1/b/audit-bucket/o?uploadType=multipart");
            assertThat(request.getHeader("Authorization")).isEqualTo("Bearer ya29.token");
            assertThat(request.getHeader("Content-Type")).startsWith("multipart/related; boundary=");
            assertThat(body)
                    .contains("\"name\":\"audit/gw-1/2026/12/08/10/0000000001.jsonl\"")
                    .contains("\"sha256\":\"abc\"").contains("\"previous-sha256\":\"def\"")
                    .contains("Content-Type: application/x-ndjson")
                    .contains("line\n");
        }
    }

    @Test
    void sendsNoAuthorizationHeaderWhenThereIsNoToken() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
            server.start();

            store(server, null).put("k.jsonl", new byte[0], Map.of());

            assertThat(server.takeRequest().getHeader("Authorization")).isNull();
        }
    }

    @Test
    void anUnsuccessfulStatusIsAnIoFailureThatDoesNotEchoTheToken() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(403));
            server.start();

            assertThatThrownBy(() -> store(server, "ya29.token").put("k.jsonl", new byte[0], Map.of()))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("403")
                    .hasMessageNotContaining("ya29");
        }
    }
}
