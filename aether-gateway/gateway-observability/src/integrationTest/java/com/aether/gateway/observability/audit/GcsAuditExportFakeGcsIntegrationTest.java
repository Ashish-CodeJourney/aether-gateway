package com.aether.gateway.observability.audit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

class GcsAuditExportFakeGcsIntegrationTest {

    private static final String BUCKET = "aether-audit";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static GenericContainer<?> gcs;
    private static URI endpoint;

    @BeforeAll
    static void startFakeGcs() throws Exception {
        gcs = new GenericContainer<>("fsouza/fake-gcs-server:latest")
                .withCommand("-scheme", "http", "-port", "4443")
                .withExposedPorts(4443)
                .waitingFor(Wait.forHttp("/storage/v1/b").forPort(4443));
        gcs.start();
        endpoint = URI.create("http://" + gcs.getHost() + ":" + gcs.getMappedPort(4443));
        HttpResponse<String> created = HTTP.send(HttpRequest.newBuilder(URI.create(endpoint + "/storage/v1/b"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"" + BUCKET + "\"}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(200);
    }

    @AfterAll
    static void stopFakeGcs() {
        gcs.stop();
    }

    private static List<String> keys(String prefix) throws Exception {
        String listing = HTTP.send(HttpRequest.newBuilder(URI.create(endpoint + "/storage/v1/b/" + BUCKET + "/o?prefix="
                + URLEncoder.encode(prefix, StandardCharsets.UTF_8))).build(), HttpResponse.BodyHandlers.ofString()).body();
        return StreamSupport.stream(JSON.readTree(listing).path("items").spliterator(), false)
                .map(item -> item.get("name").asString()).sorted().toList();
    }

    private static byte[] object(String key) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(endpoint + "/download/storage/v1/b/" + BUCKET + "/o/"
                + URLEncoder.encode(key, StandardCharsets.UTF_8) + "?alt=media")).build(), HttpResponse.BodyHandlers.ofByteArray()).body();
    }

    @Test
    void writesCompleteHourlyFilesWhoseChecksumsFormAValidChain() throws Exception {
        String prefix = "audit/" + UUID.randomUUID();
        GcsObjectStore store = new GcsObjectStore(new GcsObjectStore.Settings(endpoint, BUCKET), () -> null, Duration.ofSeconds(10));

        AuditChainAssertions.exportThreeHours(store, prefix);

        List<String> keys = keys(prefix);
        assertThat(keys).containsExactlyElementsOf(AuditChainAssertions.expectedKeys(prefix));
        AuditChainAssertions.assertValidChain(keys, GcsAuditExportFakeGcsIntegrationTest::object);
    }
}
