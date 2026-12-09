package com.aether.gateway.observability.audit;

import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

public class GcsObjectStore implements ObjectStore {

    public record Settings(URI endpoint, String bucket) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Settings settings;
    private final Supplier<String> accessToken;
    private final Duration timeout;
    private final HttpClient client;

    public GcsObjectStore(Settings settings, Supplier<String> accessToken, Duration timeout) {
        this.settings = settings;
        this.accessToken = accessToken;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public void put(String key, byte[] body, Map<String, String> metadata) throws IOException, InterruptedException {
        String boundary = "aether-" + UUID.randomUUID();
        String base = settings.endpoint().toString().replaceAll("/+$", "");
        URI uri = URI.create(base + "/upload/storage/v1/b/"
                + URLEncoder.encode(settings.bucket(), StandardCharsets.UTF_8) + "/o?uploadType=multipart");
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "multipart/related; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart(boundary, key, body, metadata)));
        String token = accessToken.get();
        if (token != null && !token.isBlank()) {
            request.header("Authorization", "Bearer " + token);
        }
        int status = client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("GCS upload of " + key + " returned HTTP " + status);
        }
    }

    private static byte[] multipart(String boundary, String key, byte[] body, Map<String, String> metadata) {
        String json = JSON.writeValueAsString(Map.of("name", key, "contentType", "application/x-ndjson", "metadata", metadata));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + json + "\r\n"
                + "--" + boundary + "\r\nContent-Type: application/x-ndjson\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(body);
        out.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }
}
