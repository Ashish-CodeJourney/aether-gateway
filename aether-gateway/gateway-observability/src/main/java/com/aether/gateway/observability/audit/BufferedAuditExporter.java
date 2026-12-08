package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.AuditRecords;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.port.AuditExportPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

public class BufferedAuditExporter implements AuditExportPort, AutoCloseable {

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    public record Settings(String prefix, int maxRecordsPerFile, int queueCapacity, int maxAttempts,
                           Duration baseBackoff, Duration tickInterval, BodyCapture bodyCapture) {
    }

    private sealed interface Item {
    }

    private record Export(RequestLogEntry entry, RequestContent content) implements Item {
    }

    private record Stop() implements Item {
    }

    private static final Logger log = LoggerFactory.getLogger(BufferedAuditExporter.class);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(30);

    private final ObjectStore store;
    private final Settings settings;
    private final Clock clock;
    private final Sleeper sleeper;
    private final BlockingQueue<Item> queue;
    private final Counter exported;
    private final Counter uploadFailed;
    private final Counter dropped;
    private final Thread worker;
    private AuditChain chain;

    public BufferedAuditExporter(ObjectStore store, Settings settings, Clock clock, Sleeper sleeper, MeterRegistry registry) {
        this.store = store;
        this.settings = settings;
        this.clock = clock;
        this.sleeper = sleeper;
        this.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        this.exported = Counter.builder("aether.audit.records.exported").register(registry);
        this.uploadFailed = Counter.builder("aether.audit.records.failed").tag("reason", "upload").register(registry);
        this.dropped = Counter.builder("aether.audit.records.failed").tag("reason", "buffer_full").register(registry);
        this.chain = AuditChain.start(settings.prefix(), settings.maxRecordsPerFile());
        this.worker = Thread.ofPlatform().name("aether-audit-exporter").daemon(true).start(this::run);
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
        try {
            loop();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        upload(chain.flush());
    }

    private void loop() throws InterruptedException {
        while (true) {
            Item item = queue.poll(settings.tickInterval().toMillis(), TimeUnit.MILLISECONDS);
            if (item instanceof Stop) {
                return;
            }
            if (item instanceof Export export) {
                upload(append(export));
            }
            upload(chain.tick(clock.instant()));
        }
    }

    private AuditChain.Step append(Export export) {
        try {
            String line = AuditJson.line(AuditRecords.of(export.entry(), export.content(), settings.bodyCapture()));
            return chain.offer(line, export.entry().createdAt());
        } catch (RuntimeException e) {
            log.warn("audit record {} could not be rendered", export.entry().id(), e);
            uploadFailed.increment();
            return new AuditChain.Step(chain, List.of());
        }
    }

    private void upload(AuditChain.Step step) {
        chain = step.chain();
        step.sealed().forEach(this::deliver);
    }

    private void deliver(AuditFile file) {
        for (int attempt = 1; attempt <= settings.maxAttempts(); attempt++) {
            if (attemptOnce(file)) {
                exported.increment(file.records());
                return;
            }
            if (attempt < settings.maxAttempts() && !backoff(attempt)) {
                break;
            }
        }
        log.warn("audit file {} with {} records not exported after {} attempts", file.objectKey(), file.records(), settings.maxAttempts());
        uploadFailed.increment(file.records());
    }

    private boolean attemptOnce(AuditFile file) {
        try {
            store.put(file.objectKey(), file.body(), Map.of("sha256", file.sha256(), "previous-sha256", file.previousSha256()));
            return true;
        } catch (IOException | RuntimeException e) {
            log.debug("audit file {} upload attempt failed", file.objectKey(), e);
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
}
