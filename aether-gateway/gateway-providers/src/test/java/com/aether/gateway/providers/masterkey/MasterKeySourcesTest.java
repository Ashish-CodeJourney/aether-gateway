package com.aether.gateway.providers.masterkey;

import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MasterKeySourcesTest {

    private static final String KEY = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void aFileSourceReadsTheKeyFromAMountedSecretFile(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("master-key"), KEY + "\n");

        assertThat(new FileMasterKeySource(file).currentKey()).contains(KEY);
    }

    @Test
    void aMissingOrEmptyKeyFileFailsStartupNamingThePathOnly(@TempDir Path dir) throws Exception {
        assertThatThrownBy(() -> new FileMasterKeySource(dir.resolve("absent")).currentKey())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("absent");
        Path empty = Files.writeString(dir.resolve("empty"), " \n");
        assertThatThrownBy(() -> new FileMasterKeySource(empty).currentKey())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("empty");
    }

    @Test
    void anAwsKmsSourceUnwrapsTheMasterKeyWithASignedDecryptCall() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/x-amz-json-1.1")
                    .setBody("{\"KeyId\":\"arn:aws:kms:eu-west-1:111122223333:key/abc\",\"Plaintext\":\"" + KEY + "\"}"));
            server.start();

            AwsKmsMasterKeySource source = new AwsKmsMasterKeySource(new AwsKmsMasterKeySource.Settings(
                    URI.create(server.url("/").toString()), "eu-west-1", "d3JhcHBlZA==", "alias/aether"),
                    AwsCredentialsProvider.fixed(new AwsCredentials("AKIDEXAMPLE", "secret", null)), Duration.ofSeconds(5), CLOCK);

            assertThat(source.currentKey()).contains(KEY);

            RecordedRequest request = server.takeRequest();
            assertThat(request.getMethod()).isEqualTo("POST");
            assertThat(request.getHeader("X-Amz-Target")).isEqualTo("TrentService.Decrypt");
            assertThat(request.getHeader("Content-Type")).startsWith("application/x-amz-json-1.1");
            assertThat(request.getHeader("Authorization"))
                    .startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261209/eu-west-1/kms/aws4_request");
            assertThat(request.getBody().readUtf8())
                    .contains("\"CiphertextBlob\":\"d3JhcHBlZA==\"")
                    .contains("\"KeyId\":\"alias/aether\"");
        }
    }

    @Test
    void aKmsRefusalFailsStartupWithoutEchoingTheResponseBody() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(400)
                    .setBody("{\"__type\":\"InvalidCiphertextException\",\"message\":\"sensitive detail\"}"));
            server.start();

            AwsKmsMasterKeySource source = new AwsKmsMasterKeySource(new AwsKmsMasterKeySource.Settings(
                    URI.create(server.url("/").toString()), "eu-west-1", "d3JhcHBlZA==", null),
                    AwsCredentialsProvider.fixed(new AwsCredentials("AKIDEXAMPLE", "secret", null)), Duration.ofSeconds(5), CLOCK);

            assertThatThrownBy(source::currentKey)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("400")
                    .hasMessageContaining("InvalidCiphertextException")
                    .hasMessageNotContaining("sensitive detail");
        }
    }

    @Test
    void anAwsKmsSourceWithNoAwsCredentialsFailsClearly() {
        AwsKmsMasterKeySource source = new AwsKmsMasterKeySource(new AwsKmsMasterKeySource.Settings(
                null, "eu-west-1", "d3JhcHBlZA==", null), java.util.Optional::empty, Duration.ofSeconds(5), CLOCK);

        assertThatThrownBy(source::currentKey).isInstanceOf(IllegalStateException.class).hasMessageContaining("AWS credentials");
    }
}
