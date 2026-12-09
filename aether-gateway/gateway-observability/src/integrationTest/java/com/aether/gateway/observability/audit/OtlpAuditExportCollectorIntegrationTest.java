package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OtlpAuditExportCollectorIntegrationTest {

    private static final String CONFIG = """
            receivers:
              otlp:
                protocols:
                  http:
                    endpoint: 0.0.0.0:4318
            exporters:
              debug:
                verbosity: detailed
            service:
              pipelines:
                logs:
                  receivers: [otlp]
                  exporters: [debug]
            """;

    @Test
    void anOpenTelemetryCollectorReceivesTheAuditRecordsWithoutPromptText() throws InterruptedException {
        try (GenericContainer<?> collector = new GenericContainer<>("otel/opentelemetry-collector:latest")
                .withCopyToContainer(Transferable.of(CONFIG), "/etc/otelcol/config.yaml")
                .withCommand("--config=/etc/otelcol/config.yaml")
                .withExposedPorts(4318)
                .waitingFor(Wait.forLogMessage(".*Everything is ready.*", 1))) {
            collector.start();
            URI endpoint = URI.create("http://" + collector.getHost() + ":" + collector.getMappedPort(4318) + "/v1/logs");
            OtlpLogsAuditExporter exporter = new OtlpLogsAuditExporter(new OtlpLogsAuditExporter.Settings(
                    endpoint, Map.of(), "gw-it", 100, 100, 3, Duration.ofMillis(100), Duration.ofMillis(50),
                    BodyCapture.NONE, Duration.ofSeconds(10)), Thread::sleep, new SimpleMeterRegistry());
            UUID id = UUID.randomUUID();

            exporter.export(new RequestLogEntry(id, UUID.randomUUID(), null, "chat-default", "gemini", "gemini-2.5-flash",
                    null, null, false, "MISS", null, 5, 7, new BigDecimal("0.0001"), BigDecimal.ZERO, 10, 20, 1,
                    List.of("gemini"), "OK", null, Instant.now(), null, List.of()), new RequestContent("user: secret prompt", "reply"));
            exporter.close();

            Instant deadline = Instant.now().plusSeconds(20);
            while (!collector.getLogs().contains(id.toString()) && Instant.now().isBefore(deadline)) {
                Thread.sleep(200);
            }
            assertThat(collector.getLogs()).contains(id.toString()).contains("aether.audit.provider").contains("gw-it");
            assertThat(collector.getLogs()).doesNotContain("secret prompt");
        }
    }
}
