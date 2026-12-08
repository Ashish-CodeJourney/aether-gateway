package com.aether.gateway.observability.audit;

import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;
import com.aether.gateway.core.sigv4.SigV4Signer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

public class S3ObjectStore implements ObjectStore {

    public record Settings(URI endpoint, String region, String bucket, AwsCredentials credentials) {
    }

    private final Settings settings;
    private final Duration timeout;
    private final Clock clock;
    private final HttpClient client;

    public S3ObjectStore(Settings settings, Duration timeout, Clock clock) {
        this.settings = settings;
        this.timeout = timeout;
        this.clock = clock;
        this.client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public void put(String key, byte[] body, Map<String, String> metadata) throws IOException, InterruptedException {
        String basePath = settings.endpoint().getRawPath() == null ? "" : settings.endpoint().getRawPath().replaceAll("/+$", "");
        String path = basePath + "/" + settings.bucket() + "/" + key;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-amz-content-sha256", sha256Hex(body));
        metadata.forEach((name, value) -> headers.put("x-amz-meta-" + name, value));
        Map<String, String> signed = SigV4Signer.sign(
                new SigV4Request("PUT", settings.endpoint().getRawAuthority(), path, "", headers, body),
                settings.credentials(), new SigV4Scope(settings.region(), "s3"), clock.instant());
        HttpRequest.Builder request = HttpRequest.newBuilder(settings.endpoint().resolve(path))
                .timeout(timeout)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(request::header);
        signed.forEach(request::header);
        int status = client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("S3 PUT of " + key + " returned HTTP " + status);
        }
    }

    private static String sha256Hex(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
