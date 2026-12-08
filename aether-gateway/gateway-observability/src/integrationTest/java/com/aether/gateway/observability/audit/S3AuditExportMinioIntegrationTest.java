package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;
import com.aether.gateway.core.sigv4.SigV4Signer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class S3AuditExportMinioIntegrationTest {

    private static final String BUCKET = "aether-audit";
    private static final AwsCredentials CREDENTIALS = new AwsCredentials("minioadmin", "minioadmin", null);
    private static final String REGION = "us-east-1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Pattern KEY = Pattern.compile("<Key>([^<]+)</Key>");

    private static GenericContainer<?> minio;
    private static URI endpoint;

    @BeforeAll
    static void startMinio() throws Exception {
        minio = new GenericContainer<>("cgr.dev/chainguard/minio:latest")
                .withCommand("server", "/data")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));
        minio.start();
        endpoint = URI.create("http://" + minio.getHost() + ":" + minio.getMappedPort(9000));
        assertThat(send("PUT", "/" + BUCKET, "", new byte[0]).statusCode()).isEqualTo(200);
    }

    @AfterAll
    static void stopMinio() {
        minio.stop();
    }

    private static HttpResponse<byte[]> send(String method, String path, String query, byte[] body) throws Exception {
        Map<String, String> headers = Map.of("x-amz-content-sha256", sha256(body));
        Map<String, String> signed = SigV4Signer.sign(new SigV4Request(method, endpoint.getRawAuthority(), path, query, headers, body),
                CREDENTIALS, new SigV4Scope(REGION, "s3"), Instant.now());
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(endpoint + path + (query.isEmpty() ? "" : "?" + query)))
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(request::header);
        signed.forEach(request::header);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static List<String> keys(String prefix) throws Exception {
        String listing = new String(send("GET", "/" + BUCKET, "list-type=2&prefix=" + prefix, new byte[0]).body(), StandardCharsets.UTF_8);
        return KEY.matcher(listing).results().map(match -> match.group(1)).sorted().toList();
    }

    private static byte[] object(String key) throws Exception {
        return send("GET", "/" + BUCKET + "/" + key, "", new byte[0]).body();
    }

    private static RequestLogEntry entry(Instant at, int n) {
        return new RequestLogEntry(
                UUID.randomUUID(), UUID.fromString("11111111-1111-1111-1111-111111111111"), null, "chat-default", "openai",
                "gpt-4o-mini", null, null, false, "MISS", null, n, n, new BigDecimal("0.001"), BigDecimal.ZERO,
                10, 20, 1, List.of("openai"), "OK", null, at, null, List.of());
    }

    @Test
    void writesCompleteHourlyFilesWhoseChecksumsFormAValidChain() throws Exception {
        String prefix = "audit/" + UUID.randomUUID();
        S3ObjectStore store = new S3ObjectStore(new S3ObjectStore.Settings(endpoint, REGION, BUCKET, CREDENTIALS),
                Duration.ofSeconds(10), Clock.systemUTC());
        BufferedAuditExporter exporter = new BufferedAuditExporter(store,
                new BufferedAuditExporter.Settings(prefix, 1000, 100, 3, Duration.ofMillis(100), Duration.ofMillis(50), BodyCapture.NONE),
                Clock.fixed(Instant.parse("2026-12-08T09:00:00Z"), java.time.ZoneOffset.UTC), Thread::sleep, new SimpleMeterRegistry());
        List<Instant> hours = List.of(
                Instant.parse("2026-12-08T09:05:00Z"), Instant.parse("2026-12-08T10:05:00Z"), Instant.parse("2026-12-08T11:05:00Z"));

        hours.forEach(hour -> IntStream.range(0, 5).forEach(n ->
                exporter.export(entry(hour.plusSeconds(n), n), new RequestContent("user: secret prompt", "assistant: reply"))));
        exporter.close();

        List<String> keys = keys(prefix);
        assertThat(keys).containsExactly(
                prefix + "/2026/12/08/09/0000000001.jsonl",
                prefix + "/2026/12/08/10/0000000002.jsonl",
                prefix + "/2026/12/08/11/0000000003.jsonl");
        String previous = AuditChain.GENESIS;
        for (String key : keys) {
            byte[] body = object(key);
            List<String> lines = new String(body, StandardCharsets.UTF_8).lines().toList();
            JsonNode header = JSON.readTree(lines.getFirst());
            JsonNode trailer = JSON.readTree(lines.getLast());
            byte[] covered = Arrays.copyOf(body, body.length - lines.getLast().getBytes(StandardCharsets.UTF_8).length - 1);

            assertThat(header.get("previousSha256").asString()).isEqualTo(previous);
            assertThat(lines).hasSize(7);
            assertThat(trailer.get("records").asInt()).isEqualTo(5);
            assertThat(trailer.get("sha256").asString()).isEqualTo(sha256(covered));
            assertThat(new String(body, StandardCharsets.UTF_8)).doesNotContain("secret prompt");
            previous = trailer.get("sha256").asString();
        }
    }
}
