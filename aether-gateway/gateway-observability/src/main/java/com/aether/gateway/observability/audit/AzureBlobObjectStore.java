package com.aether.gateway.observability.audit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class AzureBlobObjectStore implements ObjectStore {

    public static final String API_VERSION = "2021-08-06";

    public record Settings(URI endpoint, String account, String container, String accountKey) {

        @Override
        public String toString() {
            return "Settings[endpoint=" + endpoint + ", account=" + account + ", container=" + container + ", accountKey=***]";
        }
    }

    private static final String CONTENT_TYPE = "application/x-ndjson";
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.ROOT).withZone(ZoneOffset.UTC);

    private final Settings settings;
    private final Duration timeout;
    private final Clock clock;
    private final HttpClient client;

    public AzureBlobObjectStore(Settings settings, Duration timeout, Clock clock) {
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
        String path = basePath + "/" + settings.container() + "/" + key;
        Map<String, String> msHeaders = new TreeMap<>();
        msHeaders.put("x-ms-blob-type", "BlockBlob");
        msHeaders.put("x-ms-date", RFC_1123.format(clock.instant()));
        msHeaders.put("x-ms-version", API_VERSION);
        metadata.forEach((name, value) -> msHeaders.put("x-ms-meta-" + name.replace('-', '_'), value));
        String stringToSign = "PUT\n\n\n" + (body.length == 0 ? "" : body.length) + "\n\n" + CONTENT_TYPE + "\n\n\n\n\n\n\n"
                + msHeaders.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue() + "\n").collect(Collectors.joining())
                + "/" + settings.account() + path;
        HttpRequest.Builder request = HttpRequest.newBuilder(settings.endpoint().resolve(path))
                .timeout(timeout)
                .header("Content-Type", CONTENT_TYPE)
                .header("Authorization", "SharedKey " + settings.account() + ":" + sign(stringToSign))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        msHeaders.forEach(request::header);
        int status = client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("Azure Blob PUT of " + key + " returned HTTP " + status);
        }
    }

    private String sign(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(settings.accountKey()), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Azure Blob request could not be signed", e);
        }
    }
}
