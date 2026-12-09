package com.aether.gateway.observability.audit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AzureBlobObjectStoreTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:15:30Z"), ZoneOffset.UTC);
    private static final String KEY = Base64.getEncoder().encodeToString("account-key-bytes".getBytes(StandardCharsets.UTF_8));

    private static AzureBlobObjectStore store(MockWebServer server) {
        return new AzureBlobObjectStore(new AzureBlobObjectStore.Settings(
                URI.create(server.url("/devstoreaccount1").toString()), "devstoreaccount1", "audit", KEY), Duration.ofSeconds(5), CLOCK);
    }

    @Test
    void putsABlockBlobSignedWithSharedKeyAndMetadata() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(201));
            server.start();

            store(server).put("audit/gw-1/0000000001.jsonl", "line\n".getBytes(StandardCharsets.UTF_8),
                    Map.of("sha256", "abc", "previous-sha256", "def"));

            RecordedRequest request = server.takeRequest();
            assertThat(request.getMethod()).isEqualTo("PUT");
            assertThat(request.getPath()).isEqualTo("/devstoreaccount1/audit/audit/gw-1/0000000001.jsonl");
            assertThat(request.getBody().readUtf8()).isEqualTo("line\n");
            assertThat(request.getHeader("x-ms-blob-type")).isEqualTo("BlockBlob");
            assertThat(request.getHeader("x-ms-date")).isEqualTo("Tue, 08 Dec 2026 10:15:30 GMT");
            assertThat(request.getHeader("x-ms-meta-sha256")).isEqualTo("abc");
            assertThat(request.getHeader("x-ms-meta-previous_sha256")).isEqualTo("def");
            String stringToSign = "PUT\n\n\n5\n\napplication/x-ndjson\n\n\n\n\n\n\n"
                    + "x-ms-blob-type:BlockBlob\n"
                    + "x-ms-date:Tue, 08 Dec 2026 10:15:30 GMT\n"
                    + "x-ms-meta-previous_sha256:def\n"
                    + "x-ms-meta-sha256:abc\n"
                    + "x-ms-version:" + AzureBlobObjectStore.API_VERSION + "\n"
                    + "/devstoreaccount1/devstoreaccount1/audit/audit/gw-1/0000000001.jsonl";
            assertThat(request.getHeader("Authorization")).isEqualTo("SharedKey devstoreaccount1:" + hmac(stringToSign));
        }
    }

    @Test
    void anUnsuccessfulStatusIsAnIoFailure() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(403));
            server.start();

            assertThatThrownBy(() -> store(server).put("k.jsonl", new byte[0], Map.of()))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("403")
                    .hasMessageNotContaining(KEY);
        }
    }

    private static String hmac(String text) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Base64.getDecoder().decode(KEY), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }
}
