package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.AuditRecord;
import com.aether.gateway.core.domain.audit.AuditRecords;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.port.AuditExportPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

public class OtlpLogsAuditExporter implements AuditExportPort, AutoCloseable {

    public record Settings(URI endpoint, Map<String, String> headers, String instanceId, int maxBatch, int queueCapacity,
                           int maxAttempts, Duration baseBackoff, Duration tickInterval, BodyCapture bodyCapture, Duration timeout) {

        @Override
        public String toString() {
            return "Settings[endpoint=" + endpoint + ", headers=" + headers.keySet() + ", instanceId=" + instanceId + "]";
        }
    }

    private sealed interface Item {
    }

    private record Export(RequestLogEntry entry, RequestContent content) implements Item {
    }

    private record Stop() implements Item {
    }

    private static final Logger log = LoggerFactory.getLogger(OtlpLogsAuditExporter.class);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(30);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Settings settings;
    private final BufferedAuditExporter.Sleeper sleeper;
    private final BlockingQueue<Item> queue;
    private final HttpClient client;
    private final Counter exported;
    private final Counter uploadFailed;
    private final Counter dropped;
    private final Thread worker;

    public OtlpLogsAuditExporter(Settings settings, BufferedAuditExporter.Sleeper sleeper, MeterRegistry registry) {
        this.settings = settings;
        this.sleeper = sleeper;
        this.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        this.client = HttpClient.newBuilder()
                .connectTimeout(settings.timeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.exported = Counter.builder("aether.audit.records.exported").register(registry);
        this.uploadFailed = Counter.builder("aether.audit.records.failed").tag("reason", "upload").register(registry);
        this.dropped = Counter.builder("aether.audit.records.failed").tag("reason", "buffer_full").register(registry);
        this.worker = Thread.ofPlatform().name("aether-audit-otlp-exporter").daemon(true).start(this::run);
    }

    @Override
    public void export(RequestLogEntry entry, RequestContent content) {
        if (!queue.offer(new Export(entry, content))) {
            dropped.increment();
        }
    }

    @Override
    public void close() {
        try {
            queue.put(new Stop());
            worker.join(CLOSE_TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        List<AuditRecord> batch = new ArrayList<>();
        try {
            while (true) {
                Item item = queue.poll(settings.tickInterval().toMillis(), TimeUnit.MILLISECONDS);
                if (item instanceof Stop) {
                    break;
                }
                if (item instanceof Export export) {
                    render(export, batch);
                }
                if (batch.size() >= settings.maxBatch() || (item == null && !batch.isEmpty())) {
                    deliver(List.copyOf(batch));
                    batch.clear();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!batch.isEmpty()) {
            deliver(List.copyOf(batch));
        }
    }

    private void render(Export export, List<AuditRecord> batch) {
        try {
            batch.add(AuditRecords.of(export.entry(), export.content(), settings.bodyCapture()));
        } catch (RuntimeException e) {
            log.warn("audit record {} could not be rendered", export.entry().id(), e);
            uploadFailed.increment();
        }
    }

    private void deliver(List<AuditRecord> batch) {
        byte[] body = JSON.writeValueAsBytes(payload(batch));
        for (int attempt = 1; attempt <= settings.maxAttempts(); attempt++) {
            if (attemptOnce(body)) {
                exported.increment(batch.size());
                return;
            }
            if (attempt < settings.maxAttempts() && !backoff(attempt)) {
                break;
            }
        }
        log.warn("{} audit records not exported to OTLP after {} attempts", batch.size(), settings.maxAttempts());
        uploadFailed.increment(batch.size());
    }

    private boolean attemptOnce(byte[] body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(settings.endpoint())
                    .timeout(settings.timeout())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            settings.headers().forEach(request::header);
            int status = client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status >= 200 && status < 300) {
                return true;
            }
            log.debug("OTLP audit export attempt returned HTTP {}", status);
            return false;
        } catch (IOException | RuntimeException e) {
            log.debug("OTLP audit export attempt failed: {}", e.getClass().getSimpleName());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean backoff(int attempt) {
        try {
            sleeper.sleep(settings.baseBackoff().multipliedBy(1L << (attempt - 1)));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Map<String, Object> payload(List<AuditRecord> batch) {
        Map<String, Object> resource = Map.of("attributes", List.of(
                attribute("service.name", "aether-gateway"),
                attribute("service.instance.id", settings.instanceId())));
        Map<String, Object> scope = Map.of("name", "aether.audit");
        List<Map<String, Object>> records = batch.stream().map(OtlpLogsAuditExporter::logRecord).toList();
        return Map.of("resourceLogs", List.of(Map.of(
                "resource", resource,
                "scopeLogs", List.of(Map.of("scope", scope, "logRecords", records)))));
    }

    private static Map<String, Object> logRecord(AuditRecord record) {
        long nanos = record.timestamp() == null ? 0L
                : record.timestamp().getEpochSecond() * 1_000_000_000L + record.timestamp().getNano();
        return Map.of(
                "timeUnixNano", String.valueOf(nanos),
                "severityNumber", 9,
                "severityText", "INFO",
                "body", Map.of("stringValue", AuditJson.line(record)),
                "attributes", List.of(
                        attribute("event.name", "aether.audit.request"),
                        attribute("aether.audit.id", Objects.toString(record.id(), "")),
                        attribute("aether.audit.route", Objects.toString(record.route(), "")),
                        attribute("aether.audit.provider", Objects.toString(record.provider(), "")),
                        attribute("aether.audit.model", Objects.toString(record.model(), "")),
                        attribute("aether.audit.status", Objects.toString(record.status(), ""))));
    }

    private static Map<String, Object> attribute(String key, String value) {
        return Map.of("key", key, "value", Map.of("stringValue", value));
    }
}
