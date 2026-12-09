package com.aether.gateway.providers.masterkey;

import com.aether.gateway.core.port.MasterKeySource;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;
import com.aether.gateway.core.sigv4.SigV4Signer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Issue #115: envelope encryption with AWS KMS. The master key is stored
 * only as a KMS-wrapped blob ({@code CiphertextBlob} from
 * {@code aws kms encrypt} or {@code generate-data-key}); at startup one
 * SigV4-signed {@code Decrypt} call unwraps it, using the standard AWS
 * credential chain. The unwrapped key lives only in memory. A failure
 * names the HTTP status and AWS error type, never the response body.
 */
public final class AwsKmsMasterKeySource implements MasterKeySource {

    public record Settings(URI endpoint, String region, String wrappedKey, String keyId) {
        @Override
        public String toString() {
            return "Settings[endpoint=" + endpoint + ", region=" + region + ", keyId=" + keyId + "]";
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Settings settings;
    private final AwsCredentialsProvider credentials;
    private final Duration timeout;
    private final Clock clock;

    public AwsKmsMasterKeySource(Settings settings, AwsCredentialsProvider credentials, Duration timeout, Clock clock) {
        this.settings = settings;
        this.credentials = credentials;
        this.timeout = timeout;
        this.clock = clock;
    }

    @Override
    public Optional<String> currentKey() {
        AwsCredentials resolved = credentials.resolve().orElseThrow(() -> new IllegalStateException(
                "No AWS credentials were found to call KMS Decrypt for the credential master key"));
        URI endpoint = settings.endpoint() != null ? settings.endpoint() : URI.create("https://kms." + settings.region() + ".amazonaws.com/");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("CiphertextBlob", settings.wrappedKey());
        if (settings.keyId() != null && !settings.keyId().isBlank()) {
            payload.put("KeyId", settings.keyId());
        }
        byte[] body = JSON.writeValueAsBytes(payload);
        String path = endpoint.getRawPath() == null || endpoint.getRawPath().isEmpty() ? "/" : endpoint.getRawPath();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("content-type", "application/x-amz-json-1.1");
        headers.put("x-amz-target", "TrentService.Decrypt");
        Map<String, String> signed = SigV4Signer.sign(new SigV4Request("POST", endpoint.getRawAuthority(), path, "", headers, body),
                resolved, new SigV4Scope(settings.region(), "kms"), clock.instant());
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint.resolve(path))
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(request::header);
        signed.forEach(request::header);
        HttpResponse<String> response = send(request.build());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("KMS Decrypt of the credential master key returned HTTP " + response.statusCode()
                    + errorType(response.body()));
        }
        JsonNode plaintext = JSON.readTree(response.body()).get("Plaintext");
        if (plaintext == null || plaintext.asText().isBlank()) {
            throw new IllegalStateException("KMS Decrypt of the credential master key returned no plaintext");
        }
        return Optional.of(plaintext.asText());
    }

    private HttpResponse<String> send(HttpRequest request) {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("KMS Decrypt of the credential master key failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while unwrapping the credential master key with KMS");
        }
    }

    private static String errorType(String body) {
        try {
            JsonNode type = JSON.readTree(body).get("__type");
            return type == null ? "" : " (" + type.asText() + ")";
        } catch (RuntimeException e) {
            return "";
        }
    }
}
