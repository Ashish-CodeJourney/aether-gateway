package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class BufferedAuditExporterTest {

    private static final UUID KEY = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:30:00Z"), ZoneOffset.UTC);

    private record Put(String key, String body, Map<String, String> metadata) {
    }

    private static final class RecordingStore implements ObjectStore {
        private final List<Put> puts = new CopyOnWriteArrayList<>();
        private final AtomicInteger failuresLeft;

        private RecordingStore(int failures) {
            this.failuresLeft = new AtomicInteger(failures);
        }

        @Override
        public void put(String key, byte[] body, Map<String, String> metadata) throws IOException {
            if (failuresLeft.getAndDecrement() > 0) {
                throw new IOException("storage unavailable");
            }
            puts.add(new Put(key, new String(body, StandardCharsets.UTF_8), Map.copyOf(metadata)));
        }
    }

    private static BufferedAuditExporter.Settings settings(int maxRecords, int queueCapacity, BodyCapture capture) {
        return new BufferedAuditExporter.Settings("audit/gw-1", maxRecords, queueCapacity, 3, Duration.ofSeconds(1),
                Duration.ofMillis(50), capture);
    }

    private static RequestLogEntry entry(Instant at) {
        return new RequestLogEntry(
                UUID.randomUUID(), KEY, null, "chat-default", "openai", "gpt-4o-mini",
                null, null, false, "MISS", null, 12, 34, new BigDecimal("0.0012"), BigDecimal.ZERO,
                40, 120, 1, List.of("openai"), "OK", null, at, null, List.of());
    }

    private static final RequestContent CONTENT = new RequestContent("user: write to jane@corp.io", "assistant: done");
    private static final Instant TEN_FIFTEEN = Instant.parse("2026-12-08T10:15:00Z");

    private static double counter(SimpleMeterRegistry registry, String name) {
        return registry.find(name).counters().stream().mapToDouble(c -> c.count()).sum();
    }

    @Test
    void uploadsBufferedRecordsAsOneFileWhenClosed() {
        RecordingStore store = new RecordingStore(0);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BufferedAuditExporter exporter = new BufferedAuditExporter(store, settings(100, 10, BodyCapture.NONE), CLOCK, d -> { }, registry);

        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.close();

        assertThat(store.puts).singleElement().satisfies(put -> {
            assertThat(put.key()).isEqualTo("audit/gw-1/2026/12/08/10/0000000001.jsonl");
            assertThat(put.body().lines()).hasSize(4);
            assertThat(put.metadata()).containsEntry("previous-sha256", AuditChain.GENESIS).containsKey("sha256");
        });
        assertThat(counter(registry, "aether.audit.records.exported")).isEqualTo(2);
        assertThat(counter(registry, "aether.audit.records.failed")).isZero();
    }

    @Test
    void leavesNoPromptTextInTheExportWhenBodyCaptureIsOff() {
        RecordingStore store = new RecordingStore(0);
        BufferedAuditExporter exporter = new BufferedAuditExporter(store, settings(100, 10, BodyCapture.NONE), CLOCK, d -> { }, new SimpleMeterRegistry());

        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.close();

        assertThat(store.puts.getFirst().body()).doesNotContain("write to").doesNotContain("jane@corp.io").doesNotContain("\"prompt\"");
    }

    @Test
    void capturesRedactedBodiesForKeysThatOptIn() {
        RecordingStore store = new RecordingStore(0);
        BufferedAuditExporter exporter = new BufferedAuditExporter(
                store, settings(100, 10, new BodyCapture(Set.of(KEY.toString()))), CLOCK, d -> { }, new SimpleMeterRegistry());

        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.close();

        assertThat(store.puts.getFirst().body()).contains("user: write to [EMAIL_1]").doesNotContain("jane@corp.io");
    }

    @Test
    void retriesAFailedUploadWithExponentialBackoff() {
        RecordingStore store = new RecordingStore(2);
        List<Duration> sleeps = new CopyOnWriteArrayList<>();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BufferedAuditExporter exporter = new BufferedAuditExporter(store, settings(100, 10, BodyCapture.NONE), CLOCK, sleeps::add, registry);

        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.close();

        assertThat(store.puts).hasSize(1);
        assertThat(sleeps).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));
        assertThat(counter(registry, "aether.audit.records.exported")).isEqualTo(1);
    }

    @Test
    void countsRecordsAsFailedWhenEveryAttemptFailsWithoutThrowingToTheCaller() {
        RecordingStore store = new RecordingStore(Integer.MAX_VALUE);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BufferedAuditExporter exporter = new BufferedAuditExporter(store, settings(100, 10, BodyCapture.NONE), CLOCK, d -> { }, registry);

        assertThatCode(() -> {
            exporter.export(entry(TEN_FIFTEEN), CONTENT);
            exporter.export(entry(TEN_FIFTEEN), CONTENT);
            exporter.close();
        }).doesNotThrowAnyException();

        assertThat(store.puts).isEmpty();
        assertThat(counter(registry, "aether.audit.records.failed")).isEqualTo(2);
        assertThat(counter(registry, "aether.audit.records.exported")).isZero();
    }

    @Test
    void dropsAndCountsRecordsWhenTheBufferIsFull() throws Exception {
        CountDownLatch uploading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RecordingStore recording = new RecordingStore(0);
        ObjectStore blocking = (key, body, metadata) -> {
            uploading.countDown();
            release.await(5, TimeUnit.SECONDS);
            recording.put(key, body, metadata);
        };
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BufferedAuditExporter exporter = new BufferedAuditExporter(blocking, settings(1, 1, BodyCapture.NONE), CLOCK, d -> { }, registry);

        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        assertThat(uploading.await(5, TimeUnit.SECONDS)).isTrue();
        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        release.countDown();
        exporter.close();

        assertThat(recording.puts).hasSize(2);
        assertThat(counter(registry, "aether.audit.records.failed")).isEqualTo(1);
        assertThat(counter(registry, "aether.audit.records.exported")).isEqualTo(2);
    }

    @Test
    void rollsToANewChainedFileWhenAnHourEnds() {
        RecordingStore store = new RecordingStore(0);
        BufferedAuditExporter exporter = new BufferedAuditExporter(store, settings(100, 10, BodyCapture.NONE), CLOCK, d -> { }, new SimpleMeterRegistry());

        exporter.export(entry(TEN_FIFTEEN), CONTENT);
        exporter.export(entry(Instant.parse("2026-12-08T11:01:00Z")), CONTENT);
        exporter.close();

        assertThat(store.puts).hasSize(2);
        assertThat(store.puts.get(1).metadata().get("previous-sha256")).isEqualTo(store.puts.get(0).metadata().get("sha256"));
    }
}
