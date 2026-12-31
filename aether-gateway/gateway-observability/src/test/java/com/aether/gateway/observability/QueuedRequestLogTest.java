package com.aether.gateway.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aether.gateway.core.domain.RequestLogEntry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.Collectors;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class QueuedRequestLogTest {

    private static final Duration LONG = Duration.ofSeconds(20);
    private static final QueuedRequestLog.Pace FAST =
            new QueuedRequestLog.Pace(Duration.ofMillis(5), Duration.ofMillis(20), Duration.ofMillis(100), Duration.ofMinutes(10));

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Store store = new Store();
    private final List<AutoCloseable> opened = new CopyOnWriteArrayList<>();
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    /** Keeps whole batches or nothing, as a store in a transaction does. */
    private static final class Store implements RequestLogBatchStore {
        private final List<List<UUID>> batches = new CopyOnWriteArrayList<>();
        private final Set<UUID> refused = ConcurrentHashMap.newKeySet();
        private final CountDownLatch called = new CountDownLatch(1);
        private volatile CountDownLatch gate = new CountDownLatch(0);
        private volatile boolean down;
        private volatile int downOnceWritten;
        private volatile int attempts;
        private volatile boolean confused;
        private volatile boolean interrupts;

        @Override
        public void write(List<RequestLogEntry> rows) {
            attempts++;
            called.countDown();
            try {
                gate.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            if (interrupts) {
                Thread.currentThread().interrupt();
            }
            if (down) {
                throw new Down();
            }
            if (rows.stream().anyMatch(row -> refused.contains(row.id()))) {
                throw new IllegalStateException("INSERT and hundreds of rows", new IllegalArgumentException("a row the store does not take"));
            }
            batches.add(rows.stream().map(RequestLogEntry::id).toList());
            down = batches.size() == downOnceWritten;
        }

        @Override
        public boolean isUnavailable(Throwable failure) {
            if (confused) {
                throw new StackOverflowError("in the store's own judgement");
            }
            return failure instanceof Down;
        }

        private List<UUID> rows() {
            return batches.stream().flatMap(List::stream).toList();
        }
    }

    private static final class Down extends RuntimeException {
        private Down() {
            super("no connection");
        }
    }

    @AfterEach
    void close() throws Exception {
        store.down = false;
        store.gate.countDown();
        for (AutoCloseable log : opened) {
            log.close();
        }
    }

    private QueuedRequestLog open(int capacity, int batchSize, Duration flushInterval, Duration shutdownWait) {
        return open(capacity, batchSize, flushInterval, shutdownWait, FAST);
    }

    private QueuedRequestLog open(int capacity, int batchSize, Duration flushInterval, Duration shutdownWait, QueuedRequestLog.Pace pace) {
        Logger logger = (Logger) LoggerFactory.getLogger(QueuedRequestLog.class);
        logged.start();
        logger.addAppender(logged);
        opened.add(() -> logger.detachAppender(logged));
        QueuedRequestLog log = new QueuedRequestLog(
                store, new RequestLogQueueSettings(capacity, batchSize, flushInterval, shutdownWait), registry, pace);
        opened.addFirst(log);
        return log;
    }

    private static List<RequestLogEntry> rows(int count) {
        return IntStream.range(0, count).mapToObj(i -> row()).toList();
    }

    private static RequestLogEntry row() {
        return new RequestLogEntry(
                UUID.randomUUID(), UUID.randomUUID(), null, "r", "p", "m", null, null, false, "MISS", null,
                1, 1, BigDecimal.ONE, BigDecimal.ZERO, 1, 1, 1, List.of(), "OK", null, Instant.now());
    }

    private static List<UUID> ids(List<RequestLogEntry> rows) {
        return rows.stream().map(RequestLogEntry::id).toList();
    }

    private static void until(BooleanSupplier condition) {
        long deadline = System.nanoTime() + LONG.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("waited too long").isLessThan(deadline);
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private double dropped(String reason) {
        return registry.get("aether_gateway_request_log_dropped_total").tag("reason", reason).counter().count();
    }

    private double written() {
        return registry.get("aether_gateway_request_log_written_total").counter().count();
    }

    private double depth() {
        return registry.get("aether_gateway_request_log_queue_depth").gauge().value();
    }

    private List<String> warnings() {
        return List.copyOf(logged.list).stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
    }

    private void holdTheStoreWith(QueuedRequestLog log, RequestLogEntry first) throws InterruptedException {
        store.gate = new CountDownLatch(1);
        log.log(first);
        store.called.await();
    }

    @Test
    void rowsThatWaitTogetherAreWrittenInOneBatch() throws InterruptedException {
        QueuedRequestLog log = open(100, 10, Duration.ZERO, LONG);
        List<RequestLogEntry> rows = rows(25);
        holdTheStoreWith(log, row());

        rows.forEach(log::log);
        store.gate.countDown();
        until(() -> store.rows().size() == 26);

        assertThat(store.batches).extracting(List::size).containsExactly(1, 10, 10, 5);
    }

    @Test
    void aRowWaitsForOthersNoLongerThanTheFlushInterval() {
        QueuedRequestLog log = open(100, 10, Duration.ofMillis(300), LONG);
        long start = System.nanoTime();
        rows(3).forEach(log::log);

        until(() -> store.rows().size() == 3);

        assertThat(store.batches).hasSize(1);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(290));
    }

    @Test
    void aFullBatchDoesNotWaitForTheFlushInterval() throws InterruptedException {
        QueuedRequestLog log = open(100, 3, Duration.ofMinutes(1), LONG);

        rows(2).forEach(log::log);
        Thread.sleep(100);
        log.log(row());

        until(() -> store.rows().size() == 3);
    }

    @Test
    void aBatchIsFullWhenTheQueueIs() {
        QueuedRequestLog log = open(3, 100, Duration.ofMinutes(1), LONG);

        rows(3).forEach(log::log);

        until(() -> store.rows().size() == 3);
    }

    @Test
    void rowsAreWrittenInTheOrderTheyWereLogged() {
        QueuedRequestLog log = open(10_000, 7, Duration.ZERO, LONG);
        List<RequestLogEntry> rows = rows(1_000);
        store.refused.add(rows.get(3).id());

        rows.forEach(log::log);
        until(() -> store.rows().size() == 999);

        assertThat(store.rows()).containsExactlyElementsOf(ids(rows.stream().filter(row -> row != rows.get(3)).toList()));
    }

    @Test
    void whatIsWrittenIsCountedAndTimed() {
        QueuedRequestLog log = open(100, 10, Duration.ZERO, LONG);

        rows(20).forEach(log::log);
        until(() -> written() == 20);

        assertThat(registry.get("aether_gateway_request_log_write_duration").timer().count()).isEqualTo(store.batches.size());
        assertThat(dropped("queue_full")).isZero();
        assertThat(dropped("write_failed")).isZero();
        assertThat(dropped("shutdown")).isZero();
    }

    /** What is being written counts, so that the capacity bounds the rows held in memory. */
    @Test
    void theNewestRowsAreDroppedAndCountedWhileTheQueueIsFull() throws InterruptedException {
        QueuedRequestLog log = open(5, 1, Duration.ZERO, LONG);
        List<RequestLogEntry> rows = rows(12);
        holdTheStoreWith(log, rows.getFirst());

        long start = System.nanoTime();
        rows.subList(1, 12).forEach(log::log);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("a full queue holds nobody up").isLessThan(Duration.ofSeconds(5));
        assertThat(dropped("queue_full")).isEqualTo(7);
        assertThat(depth()).isEqualTo(5);
        store.gate.countDown();
        until(() -> written() == 5);
        assertThat(store.rows()).containsExactlyElementsOf(ids(rows.subList(0, 5)));
        until(() -> depth() == 0);
    }

    @Test
    void droppedRowsAreWarnedOfOncePerIntervalWithTheirNumber() throws InterruptedException {
        QueuedRequestLog log = open(1, 1, Duration.ZERO, LONG,
                new QueuedRequestLog.Pace(Duration.ofMillis(5), Duration.ofMillis(20), Duration.ofMillis(100), Duration.ofMillis(500)));
        holdTheStoreWith(log, row());

        rows(100).forEach(log::log);
        assertThat(warnings()).singleElement().asString().startsWith("1 request-log row");
        store.gate.countDown();

        until(() -> warnings().size() == 2);
        assertThat(warnings().getLast()).startsWith("99 request-log rows").contains("queue");
    }

    /** The counters of a gateway that stops may never be scraped again. */
    @Test
    void whatWasNotWarnedOfYetIsSaidWhenTheLogCloses() throws InterruptedException {
        QueuedRequestLog log = open(1, 1, Duration.ZERO, LONG);
        holdTheStoreWith(log, row());
        rows(100).forEach(log::log);
        store.gate.countDown();

        log.close();

        assertThat(warnings()).hasSize(2).last().asString().startsWith("99 request-log rows");
    }

    @Test
    void oneRowTheStoreRefusesDoesNotTakeTheOthersWithIt() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 100, Duration.ZERO, LONG);
        List<RequestLogEntry> rows = rows(100);
        store.refused.addAll(List.of(rows.get(17).id(), rows.get(99).id()));
        holdTheStoreWith(log, row());

        rows.forEach(log::log);
        store.gate.countDown();
        until(() -> dropped("write_failed") == 2);
        until(() -> written() == 99);

        assertThat(store.rows()).containsAll(ids(rows.stream().filter(row -> !store.refused.contains(row.id())).toList()));
        assertThat(store.attempts).as("attempts for 100 rows of which 2 are bad").isLessThan(50);
        until(() -> depth() == 0);
        assertThat(warnings()).singleElement().asString().startsWith("1 request-log row").contains("refused")
                .contains(rows.get(17).id().toString()).contains("a row the store does not take").doesNotContain("INSERT");
    }

    @Test
    void rowsWaitWhileTheStoreIsDownAndAreWrittenOnceItIsBack() {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, LONG);
        List<RequestLogEntry> rows = rows(200);
        store.down = true;

        rows.forEach(log::log);
        until(() -> store.attempts >= 5);
        assertThat(depth()).isEqualTo(200);
        store.down = false;
        until(() -> written() == 200);

        assertThat(store.rows()).containsExactlyElementsOf(ids(rows));
        assertThat(warnings()).as("one line for the whole outage").singleElement().asString()
                .contains(Down.class.getName() + ": no connection").doesNotContain("{}");
        assertThat(logged.list).allMatch(line -> line.getThrowableProxy() == null);
        assertThat(dropped("write_failed")).isZero();
    }

    @Test
    void retriesOfAStoreThatIsDownBackOff() throws InterruptedException {
        QueuedRequestLog log = open(10, 1, Duration.ZERO, Duration.ofMillis(1),
                new QueuedRequestLog.Pace(Duration.ofMillis(100), Duration.ofMillis(400), Duration.ofMillis(1), LONG));
        store.down = true;

        log.log(row());
        Thread.sleep(1_000);

        assertThat(store.attempts).isBetween(2, 5);
    }

    /** A store that fails in the middle of a split must not cost the rows that have not been tried on their own. */
    @Test
    void aStoreThatGoesDownWhileABadRowIsSoughtLosesNothing() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 100, Duration.ZERO, LONG);
        List<RequestLogEntry> rows = rows(100);
        store.refused.add(rows.get(30).id());
        store.downOnceWritten = 2;
        holdTheStoreWith(log, row());
        rows.forEach(log::log);
        store.gate.countDown();

        until(() -> store.down);
        assertThat(store.rows()).as("the first row and the first quarter").hasSize(26);
        store.down = false;
        until(() -> written() == 100);

        assertThat(dropped("write_failed")).isEqualTo(1);
        assertThat(store.rows()).doesNotHaveDuplicates().hasSize(100);
    }

    @Test
    void aStoreThatThrowsAnErrorDoesNotStopTheWriter() {
        List<UUID> kept = new CopyOnWriteArrayList<>();
        RequestLogEntry bad = row();
        QueuedRequestLog log = new QueuedRequestLog(new RequestLogBatchStore() {
            @Override
            public void write(List<RequestLogEntry> rows) {
                if (rows.contains(bad)) {
                    throw new StackOverflowError();
                }
                kept.addAll(ids(rows));
            }

            @Override
            public boolean isUnavailable(Throwable failure) {
                return false;
            }
        }, RequestLogQueueSettings.DEFAULTS, registry);
        opened.add(log);
        RequestLogEntry good = row();

        log.log(bad);
        log.log(good);

        until(() -> kept.contains(good.id()));
        until(() -> dropped("write_failed") == 1);
    }

    @Test
    void drainingWritesTheBacklogWithoutWaitingForTheFlushInterval() {
        QueuedRequestLog log = open(1_000, 100, Duration.ofMinutes(1), LONG);
        List<RequestLogEntry> rows = rows(250);
        rows.forEach(log::log);

        log.drain();

        assertThat(store.rows()).containsExactlyElementsOf(ids(rows));
        assertThat(warnings()).isEmpty();
    }

    /** Requests the shutdown cut write their row moments after the web server has stopped. */
    @Test
    void rowsThatArriveWhileDrainingAndUntilTheLogIsClosedAreWritten() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 100, Duration.ofMinutes(1), LONG,
                new QueuedRequestLog.Pace(Duration.ofMillis(5), Duration.ofMillis(20), Duration.ofMillis(600), LONG));
        RequestLogEntry late = row();
        Thread cutRequest = Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            log.log(late);
        });

        log.drain();
        assertThat(store.rows()).containsExactly(late.id());
        cutRequest.join();

        RequestLogEntry later = row();
        log.log(later);
        log.close();

        assertThat(store.rows()).containsExactly(late.id(), later.id());
        assertThat(dropped("shutdown")).isZero();
    }

    @Test
    void whatCannotBeWrittenBeforeTheDeadlineIsCountedAndWarnedOfOnce() {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, Duration.ofMillis(300));
        store.down = true;
        rows(42).forEach(log::log);

        long start = System.nanoTime();
        log.drain();
        log.close();
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).isBetween(Duration.ofMillis(290), Duration.ofSeconds(5));
        assertThat(dropped("shutdown")).isEqualTo(42);
        assertThat(depth()).isZero();
        assertThat(warnings()).filteredOn(line -> line.contains("shutdown")).singleElement().asString().startsWith("42 request-log rows");
    }

    /** A connection that hangs must not hold up the shutdown, nor be counted twice when it lets go. */
    @Test
    void aStoreThatHangsDoesNotHoldUpTheShutdown() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, Duration.ofMillis(300));
        holdTheStoreWith(log, row());
        rows(4).forEach(log::log);

        log.drain();
        log.close();
        assertThat(dropped("shutdown")).isEqualTo(5);

        store.gate.countDown();
        until(() -> store.batches.size() == 1);
        Thread.sleep(50);
        assertThat(written()).isZero();
        assertThat(depth()).isZero();
        assertThat(store.rows()).as("nothing is written once the shutdown has given up").hasSize(1);
    }

    @Test
    void aRowLoggedAfterTheLogClosedIsCounted() {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, LONG);
        log.close();

        log.log(row());

        assertThat(dropped("shutdown")).isEqualTo(1);
        assertThat(store.rows()).isEmpty();
    }

    @Test
    void closingWithoutDrainingFirstStillWritesTheBacklog() {
        QueuedRequestLog log = open(1_000, 100, Duration.ofMinutes(1), LONG);
        List<RequestLogEntry> rows = rows(250);
        rows.forEach(log::log);

        log.close();

        assertThat(store.rows()).containsExactlyElementsOf(ids(rows));
    }

    @Test
    void aBriefOutageDuringTheShutdownIsRiddenOut() {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, LONG,
                new QueuedRequestLog.Pace(Duration.ofSeconds(15), Duration.ofSeconds(15), Duration.ofMillis(50), LONG));
        store.down = true;
        rows(5).forEach(log::log);
        until(() -> store.attempts == 1);
        store.down = false;

        long start = System.nanoTime();
        log.drain();

        assertThat(store.rows()).hasSize(5);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("a shutdown does not sit out a long pause").isLessThan(Duration.ofSeconds(5));
    }

    /** A context that is paused, or a checkpoint that is restored, starts the same log again. */
    @Test
    void aLogThatIsReopenedAfterADrainWritesAgainAndDrainsAgain() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 100, Duration.ofMinutes(1), LONG);
        List<RequestLogEntry> before = rows(3);
        List<RequestLogEntry> after = rows(5);
        before.forEach(log::log);
        log.drain();

        log.reopen();
        after.forEach(log::log);
        Thread.sleep(100);
        assertThat(store.rows()).as("the flush interval counts again").hasSize(3);
        log.drain();

        assertThat(store.rows()).containsExactlyElementsOf(ids(Stream.concat(before.stream(), after.stream()).toList()));
        assertThat(dropped("shutdown")).isZero();
    }

    @Test
    void aLogThatIsReopenedAfterItGaveRowsUpWritesNewOnesAndCountsTheOldOnesOnce() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, Duration.ofMillis(300));
        holdTheStoreWith(log, row());
        rows(4).forEach(log::log);
        log.drain();
        assertThat(dropped("shutdown")).isEqualTo(5);

        log.reopen();
        List<RequestLogEntry> after = rows(3);
        after.forEach(log::log);
        assertThat(depth()).isEqualTo(3);
        store.gate.countDown();
        until(() -> written() == 3);

        assertThat(store.rows()).endsWith(ids(after).toArray(UUID[]::new));
        assertThat(depth()).isZero();
        assertThat(dropped("shutdown")).isEqualTo(5);
    }

    @Test
    void aLogThatIsReopenedDoesNotTryAgainWhatItGaveUp() throws InterruptedException {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, Duration.ofMillis(100));
        store.down = true;
        holdTheStoreWith(log, row());
        log.drain();

        log.reopen();
        store.gate.countDown();
        Thread.sleep(200);
        store.down = false;
        RequestLogEntry after = row();
        log.log(after);
        until(() -> written() == 1);

        assertThat(store.rows()).containsExactly(after.id());
        assertThat(store.attempts).isEqualTo(2);
        assertThat(dropped("shutdown")).isEqualTo(1);
    }

    @Test
    void reopeningALogThatIsClosedForGoodDoesNothing() {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, LONG);
        log.close();
        log.drain();

        log.reopen();
        log.log(row());

        assertThat(dropped("shutdown")).isEqualTo(1);
    }

    @Test
    void theWriterEndsWithTheLog() {
        Set<Thread> others = writers();
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, LONG);
        Set<Thread> own = new HashSet<>(writers());
        own.removeAll(others);
        assertThat(own).hasSize(1);
        log.drain();
        assertThat(own).allMatch(Thread::isAlive);

        log.close();

        until(() -> own.stream().noneMatch(Thread::isAlive));
    }

    private static Set<Thread> writers() {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.getName().equals("request-log-writer")).collect(Collectors.toSet());
    }

    /** After the last scrape the log lines are all there is. */
    @Test
    void theWarningsOfAShutdownAddUpToItsCount() {
        QueuedRequestLog log = open(1_000, 10, Duration.ZERO, Duration.ofMillis(100));
        store.down = true;
        rows(7).forEach(log::log);

        log.drain();
        rows(20).forEach(log::log);
        log.close();
        assertThat(warnedOfAtShutdown()).isEqualTo(27);
        rows(3).forEach(log::log);

        assertThat(dropped("shutdown")).isEqualTo(30);
        assertThat(warnedOfAtShutdown()).isEqualTo(30);
    }

    private int warnedOfAtShutdown() {
        return warnings().stream().filter(line -> line.contains("shutdown")).mapToInt(line -> Integer.parseInt(line.split(" ")[0])).sum();
    }

    @Test
    void aFaultOutsideOfAWriteCostsItsBatchAndNotTheWriter() {
        QueuedRequestLog log = open(1_000, 10, Duration.ofMillis(200), LONG);
        store.confused = true;
        store.down = true;
        rows(4).forEach(log::log);

        until(() -> dropped("write_failed") == 4);
        assertThat(depth()).isZero();
        store.confused = false;
        store.down = false;
        log.log(row());

        until(() -> written() == 1);
        assertThat(warnings()).singleElement().asString().startsWith("4 request-log rows").contains("in the store's own judgement");
    }

    @Test
    void aStoreThatLeavesTheWriterInterruptedDoesNotStopIt() {
        QueuedRequestLog log = open(1_000, 1, Duration.ZERO, LONG);
        store.interrupts = true;

        rows(3).forEach(log::log);

        until(() -> written() == 3);
    }
}
