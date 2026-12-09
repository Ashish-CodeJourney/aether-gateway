package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class OtlpLogsAuditExporterTest {

    private static final UUID KEY = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant AT = Instant.parse("2026-12-08T10:15:00Z");
    private static final RequestContent CONTENT = new RequestContent("user: write to jane@corp.io", "assistant: done");
    private static final ObjectMapper JSON = new ObjectMapper();

    private static RequestLogEntry entry() {
        return new RequestLogEntry(
                UUID.randomUUID(), KEY, null, "chat-default", "anthropic", "claude-sonnet",
                null, null, false, "MISS", null, 12, 34, new BigDecimal("0.0012"), BigDecimal.ZERO,
                40, 120, 1, List.of("anthropic"), "OK", null, AT, null, List.of());
    }

    private static OtlpLogsAuditExporter exporter(MockWebServer server, BodyCapture capture, SimpleMeterRegistry registry) {
        return new OtlpLogsAuditExporter(new OtlpLogsAuditExporter.Settings(
                URI.create(server.url("/v1/logs").toString()), Map.of("authorization", "Bearer otlp-token"), "gw-1",
                100, 10, 3, Duration.ofMillis(1), Duration.ofMillis(20), capture, Duration.ofSeconds(5)), d -> { }, registry);
    }

    private static double counter(SimpleMeterRegistry registry, String name, String reason) {
        return registry.find(name).counters().stream()
                .filter(c -> reason == null || reason.equals(c.getId().getTag("reason")))
                .mapToDouble(c -> c.count()).sum();
    }

    @Test
    void sendsRecordsAsOtlpJsonLogRecordsWithConfiguredHeaders() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
            server.start();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            OtlpLogsAuditExporter exporter = exporter(server, BodyCapture.NONE, registry);

            exporter.export(entry(), CONTENT);
            exporter.export(entry(), CONTENT);
            exporter.close();

            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            String body = request.getBody().readUtf8();
            JsonNode resourceLogs = JSON.readTree(body).get("resourceLogs").get(0);
            JsonNode records = resourceLogs.get("scopeLogs").get(0).get("logRecords");
            assertThat(request.getMethod()).isEqualTo("POST");
            assertThat(request.getPath()).isEqualTo("/v1/logs");
            assertThat(request.getHeader("Content-Type")).startsWith("application/json");
            assertThat(request.getHeader("authorization")).isEqualTo("Bearer otlp-token");
            assertThat(resourceLogs.toString()).contains("\"service.name\"").contains("aether-gateway").contains("gw-1");
            assertThat(records).hasSize(2);
            assertThat(records.get(0).get("timeUnixNano").asString()).isEqualTo(String.valueOf(AT.toEpochMilli() * 1_000_000L));
            assertThat(records.get(0).get("body").get("stringValue").asString()).contains("\"provider\":\"anthropic\"");
            assertThat(records.get(0).toString()).contains("aether.audit.provider").contains("aether.audit.model");
            assertThat(body).doesNotContain("jane@corp.io");
            assertThat(counter(registry, "aether.audit.records.exported", null)).isEqualTo(2);
        }
    }

    @Test
    void capturedBodiesAreExportedRedactedForEnabledKeys() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200));
            server.start();
            OtlpLogsAuditExporter exporter = exporter(server, new BodyCapture(Set.of(KEY.toString())), new SimpleMeterRegistry());

            exporter.export(entry(), CONTENT);
            exporter.close();

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8()).contains("write to [EMAIL_1]").doesNotContain("jane@corp.io");
        }
    }

    @Test
    void retriesATransientFailureThenSucceeds() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(new MockResponse().setResponseCode(200));
            server.start();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            OtlpLogsAuditExporter exporter = exporter(server, BodyCapture.NONE, registry);

            exporter.export(entry(), CONTENT);
            exporter.close();

            assertThat(server.getRequestCount()).isEqualTo(2);
            assertThat(counter(registry, "aether.audit.records.exported", null)).isEqualTo(1);
            assertThat(counter(registry, "aether.audit.records.failed", "upload")).isZero();
        }
    }

    @Test
    void countsRecordsAsFailedWhenEveryAttemptFails() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(500));
            server.enqueue(new MockResponse().setResponseCode(500));
            server.enqueue(new MockResponse().setResponseCode(500));
            server.start();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            OtlpLogsAuditExporter exporter = exporter(server, BodyCapture.NONE, registry);

            exporter.export(entry(), CONTENT);
            exporter.close();

            assertThat(server.getRequestCount()).isEqualTo(3);
            assertThat(counter(registry, "aether.audit.records.failed", "upload")).isEqualTo(1);
            assertThat(counter(registry, "aether.audit.records.exported", null)).isZero();
        }
    }
}
