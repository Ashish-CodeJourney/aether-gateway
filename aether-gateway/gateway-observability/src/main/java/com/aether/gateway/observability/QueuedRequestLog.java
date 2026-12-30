package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.port.RequestLogPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * A request log that never holds up or fails the request it describes.
 * {@link #log} puts the row into a bounded queue; one thread writes the
 * queue to a {@link RequestLogBatchStore} in batches, in the order the
 * rows were logged.
 *
 * <p>A row that is not written is counted, in
 * {@code aether_gateway_request_log_dropped_total}, by reason:
 * <ul>
 * <li>{@code queue_full}: the queue was full, so the new row was dropped
 * and those in the queue were kept;</li>
 * <li>{@code write_failed}: the store refused this one row. A batch that
 * is refused is split until the row at fault is alone;</li>
 * <li>{@code shutdown}: the row was not written before the shutdown had
 * waited as long as it may, or was logged later still.</li>
 * </ul>
 * While the store cannot be reached no row is given up: the batch is tried
 * again, at growing intervals, and the queue fills.
 */
public class QueuedRequestLog implements RequestLogPort, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(QueuedRequestLog.class);
    private static final Pace PACE =
            new Pace(Duration.ofMillis(100), Duration.ofSeconds(2), Duration.ofMillis(500), Duration.ofSeconds(10));
    private static final Duration LONGEST_PAUSE_IN_A_SHUTDOWN = Duration.ofMillis(100);

    /** @param quiet how long no row may have arrived for a shutdown to believe that none will */
    record Pace(Duration firstPause, Duration longestPause, Duration quiet, Duration betweenWarnings) {
    }

    private enum Phase { OPEN, DRAINING, CLOSING, CLOSED }

    private final RequestLogBatchStore store;
    private final RequestLogQueueSettings settings;
    private final Pace pace;
    private final int fullBatch;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition writerHasWork = lock.newCondition();
    private final Condition rowsSettled = lock.newCondition();
    private final Deque<RequestLogEntry> waiting = new ArrayDeque<>();
    private int beingWritten;
    private Phase phase = Phase.OPEN;
    private long lastArrival;
    private long shutdownDeadline;

    private final Counter written;
    private final Timer writeDuration;
    private final Drops queueFull;
    private final Drops writeFailed;
    private final Drops shutdown;
    private final OccasionalWarning unavailable;

    public QueuedRequestLog(RequestLogBatchStore store, RequestLogQueueSettings settings, MeterRegistry registry) {
        this(store, settings, registry, PACE);
    }

    QueuedRequestLog(RequestLogBatchStore store, RequestLogQueueSettings settings, MeterRegistry registry, Pace pace) {
        this.store = store;
        this.settings = settings;
        this.pace = pace;
        this.fullBatch = Math.min(settings.batchSize(), settings.capacity());
        this.written = Counter.builder("aether_gateway_request_log_written_total").register(registry);
        this.writeDuration = Timer.builder("aether_gateway_request_log_write_duration").register(registry);
        this.queueFull = new Drops("queue_full", "the queue is full (aether.request-log.queue-capacity)", registry, pace);
        this.writeFailed = new Drops("write_failed", "refused by the store", registry, pace);
        this.shutdown = new Drops("shutdown", "not written before the wait at shutdown was over (aether.request-log.shutdown-wait)", registry, pace);
        this.unavailable = new OccasionalWarning(pace.betweenWarnings());
        registry.gauge("aether_gateway_request_log_queue_depth", this, QueuedRequestLog::rowsHeld);
        Thread.ofPlatform().name("request-log-writer").daemon(true).start(this::writeUntilClosed);
    }

    @Override
    public void log(RequestLogEntry entry) {
        Drops refusedBy = accept(entry);
        if (refusedBy != null) {
            refusedBy.add(1);
        }
    }

    private Drops accept(RequestLogEntry entry) {
        lock.lock();
        try {
            if (phase == Phase.CLOSING || phase == Phase.CLOSED) {
                return shutdown;
            }
            lastArrival = System.nanoTime();
            if (held() >= settings.capacity()) {
                return queueFull;
            }
            waiting.addLast(entry);
            if (waiting.size() == 1 || waiting.size() == fullBatch) {
                writerHasWork.signal();
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    private int held() {
        return waiting.size() + beingWritten;
    }

    private int rowsHeld() {
        return locked(this::held);
    }

    /**
     * For the shutdown, once no more requests are taken: writes what is
     * held and what still arrives, and returns when nothing has arrived for
     * a moment, or when the wait allowed for the shutdown is over. What is
     * then not written is dropped and counted. After a drain that had time
     * enough, rows are accepted and written until {@link #close}.
     */
    public void drain() {
        finish(Phase.DRAINING);
    }

    /**
     * Accepts no more rows and writes those held, within what is left of
     * the wait allowed for the shutdown, which begins here unless
     * {@link #drain} was called before.
     */
    @Override
    public void close() {
        finish(Phase.CLOSING);
    }

    private void finish(Phase next) {
        int givenUp = locked(() -> {
            if (phase == Phase.CLOSED) {
                return 0;
            }
            long now = System.nanoTime();
            if (phase == Phase.OPEN) {
                shutdownDeadline = now + settings.shutdownWait().toNanos();
            }
            phase = next;
            writerHasWork.signal();
            awaitTheRest(now);
            if (held() == 0 && next == Phase.DRAINING) {
                return 0;
            }
            int left = held();
            phase = Phase.CLOSED;
            waiting.clear();
            beingWritten = 0;
            writerHasWork.signal();
            return left;
        });
        if (givenUp > 0) {
            shutdown.add(givenUp);
        }
        if (next == Phase.CLOSING) {
            queueFull.warnOfTheLast();
            writeFailed.warnOfTheLast();
        }
    }

    private void awaitTheRest(long since) {
        while (true) {
            long now = System.nanoTime();
            long left = shutdownDeadline - now;
            long quietFor = phase == Phase.DRAINING ? pace.quiet().toNanos() - (now - Math.max(since, lastArrival)) : 0;
            if (left <= 0 || (held() == 0 && quietFor <= 0)) {
                return;
            }
            try {
                rowsSettled.awaitNanos(held() == 0 ? Math.min(left, quietFor) : left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void writeUntilClosed() {
        try {
            for (List<RequestLogEntry> batch = nextBatch(); !batch.isEmpty(); batch = nextBatch()) {
                writeOrRetry(batch);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Empty once the log is closed. */
    private List<RequestLogEntry> nextBatch() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (waiting.isEmpty()) {
                if (phase == Phase.CLOSED) {
                    return List.of();
                }
                warnOfWhatWasNotSaid();
            }
            long flushAt = System.nanoTime() + settings.flushInterval().toNanos();
            for (long left = settings.flushInterval().toNanos();
                    left > 0 && phase == Phase.OPEN && waiting.size() < fullBatch;
                    left = flushAt - System.nanoTime()) {
                writerHasWork.awaitNanos(left);
            }
            List<RequestLogEntry> batch = new ArrayList<>(Math.min(waiting.size(), settings.batchSize()));
            while (!waiting.isEmpty() && batch.size() < settings.batchSize()) {
                batch.add(waiting.removeFirst());
            }
            beingWritten = batch.size();
            return batch;
        } finally {
            lock.unlock();
        }
    }

    private void warnOfWhatWasNotSaid() throws InterruptedException {
        writerHasWork.awaitNanos(pace.betweenWarnings().toNanos());
        queueFull.warnIfDue();
        writeFailed.warnIfDue();
    }

    private void writeOrRetry(List<RequestLogEntry> batch) throws InterruptedException {
        List<RequestLogEntry> left = write(batch);
        for (Duration pause = pace.firstPause(); !left.isEmpty() && pauseUnlessClosed(pause); pause = longer(pause)) {
            left = write(left);
        }
    }

    private Duration longer(Duration pause) {
        Duration twice = pause.multipliedBy(2);
        return twice.compareTo(pace.longestPause()) > 0 ? pace.longestPause() : twice;
    }

    /** False when the log was closed meanwhile. */
    private boolean pauseUnlessClosed(Duration pause) throws InterruptedException {
        lock.lockInterruptibly();
        try {
            long pausedAt = System.nanoTime();
            while (phase != Phase.CLOSED) {
                Duration allowed = phase == Phase.OPEN || pause.compareTo(LONGEST_PAUSE_IN_A_SHUTDOWN) < 0 ? pause : LONGEST_PAUSE_IN_A_SHUTDOWN;
                long left = allowed.toNanos() - (System.nanoTime() - pausedAt);
                if (left <= 0) {
                    return true;
                }
                writerHasWork.awaitNanos(left);
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    /** Writes the rows, in halves when a row among them is refused. Returns those to try again, because the store is unavailable. */
    private List<RequestLogEntry> write(List<RequestLogEntry> rows) {
        long start = System.nanoTime();
        try {
            store.write(rows);
        } catch (RuntimeException | Error failure) {
            if (store.isUnavailable(failure)) {
                unavailable.count(1, times -> log.warn(
                        "The request log cannot be written at the moment ({} failed attempts, {} rows waiting) and is tried again: {}",
                        times, rowsHeld(), causeOf(failure)));
                return rows;
            }
            return rows.size() == 1 ? refused(rows.getFirst(), failure) : writeInHalves(rows);
        }
        settle(rows.size(), () -> {
            written.increment(rows.size());
            writeDuration.record(Duration.ofNanos(System.nanoTime() - start));
        });
        return List.of();
    }

    private List<RequestLogEntry> refused(RequestLogEntry row, Throwable failure) {
        if (settle(1, () -> writeFailed.count(1))) {
            writeFailed.warn(1, ". The last one was " + row.id() + ": " + causeOf(failure));
        }
        return List.of();
    }

    /** Not the whole failure: its message may repeat an insert of hundreds of rows. */
    private static Throwable causeOf(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause).reduce(failure, (outer, cause) -> cause);
    }

    private List<RequestLogEntry> writeInHalves(List<RequestLogEntry> rows) {
        int half = rows.size() / 2;
        List<RequestLogEntry> left = write(rows.subList(0, half));
        if (left.isEmpty()) {
            return write(rows.subList(half, rows.size()));
        }
        return rows.subList(half - left.size(), rows.size());
    }

    /** False, and nothing is counted, when a shutdown has given the rows up: it has counted them as dropped, whatever became of them. */
    private boolean settle(int rows, Runnable count) {
        return locked(() -> {
            if (phase == Phase.CLOSED) {
                return false;
            }
            beingWritten -= rows;
            count.run();
            rowsSettled.signalAll();
            return true;
        });
    }

    private <T> T locked(Supplier<T> work) {
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    /** Rows dropped for one reason: each is counted, the log gets a line now and then. */
    private static final class Drops {
        private final Counter counter;
        private final String why;
        private final OccasionalWarning warning;

        private Drops(String reason, String why, MeterRegistry registry, Pace pace) {
            this.counter = Counter.builder("aether_gateway_request_log_dropped_total").tag("reason", reason).register(registry);
            this.why = why;
            this.warning = new OccasionalWarning(pace.betweenWarnings());
        }

        private void add(int rows) {
            count(rows);
            warn(rows, "");
        }

        private void count(int rows) {
            counter.increment(rows);
        }

        private void warn(int rows, String detail) {
            warning.count(rows, unsaid -> say(unsaid, detail));
        }

        private void warnIfDue() {
            warn(0, "");
        }

        private void warnOfTheLast() {
            warning.sayWhatIsLeft(unsaid -> say(unsaid, ""));
        }

        private void say(long rows, String detail) {
            log.warn("{} request-log row{} dropped: {}{}", rows, rows == 1 ? " was" : "s were", why, detail);
        }
    }
}
