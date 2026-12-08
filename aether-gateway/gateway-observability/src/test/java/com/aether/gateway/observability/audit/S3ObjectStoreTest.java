package com.aether.gateway.observability.audit;

import com.aether.gateway.core.sigv4.AwsCredentials;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3ObjectStoreTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:15:30Z"), ZoneOffset.UTC);

    private static S3ObjectStore store(MockWebServer server) {
        URI endpoint = URI.create(server.url("/").toString());
        return new S3ObjectStore(new S3ObjectStore.Settings(endpoint, "eu-west-1", "audit-bucket",
                new AwsCredentials("AKIDEXAMPLE", "secret", null)), Duration.ofSeconds(5), CLOCK);
    }

    @Test
    void putsTheObjectPathStyleWithASigV4SignatureAndMetadata() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200));
            server.start();

            store(server).put("audit/gw-1/2026/12/08/10/0000000001.jsonl", "line\n".getBytes(StandardCharsets.UTF_8),
                    Map.of("sha256", "abc", "previous-sha256", "def"));

            RecordedRequest request = server.takeRequest();
            assertThat(request.getMethod()).isEqualTo("PUT");
            assertThat(request.getPath()).isEqualTo("/audit-bucket/audit/gw-1/2026/12/08/10/0000000001.jsonl");
            assertThat(request.getBody().readUtf8()).isEqualTo("line\n");
            assertThat(request.getHeader("Authorization"))
                    .startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261208/eu-west-1/s3/aws4_request")
                    .contains("x-amz-content-sha256").contains("x-amz-meta-sha256");
            assertThat(request.getHeader("X-Amz-Date")).isEqualTo("20261208T101530Z");
            assertThat(request.getHeader("x-amz-content-sha256"))
                    .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("line\n".getBytes(StandardCharsets.UTF_8))));
            assertThat(request.getHeader("x-amz-meta-sha256")).isEqualTo("abc");
            assertThat(request.getHeader("x-amz-meta-previous-sha256")).isEqualTo("def");
        }
    }

    @Test
    void anUnsuccessfulStatusIsAnIoFailure() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(403));
            server.start();

            assertThatThrownBy(() -> store(server).put("k.jsonl", new byte[0], Map.of()))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("403");
        }
    }
}
