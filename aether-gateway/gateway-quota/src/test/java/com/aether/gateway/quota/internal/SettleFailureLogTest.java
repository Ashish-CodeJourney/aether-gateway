package com.aether.gateway.quota.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.ConnectException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class SettleFailureLogTest {

    private static final RuntimeException DOWN = new IllegalStateException("connection refused");

    private final List<String> lines = new CopyOnWriteArrayList<>();

    @Test
    void aFailureIsLoggedAtOnceWithWhatItIsAboutAndWhy() {
        new SettleFailureLog(lines::add, Duration.ofMinutes(1)).failed("tokens", "key-1", "request-1", DOWN);

        assertThat(lines).singleElement().asString()
                .contains("tokens", "key-1", "request-1", "connection refused");
    }

    /** The outermost exception only says that Redis could not be reached, not where or why. */
    @Test
    void theFirstLineAndTheSummaryNameTheCauses() {
        var refused = new ConnectException("Connection refused");
        var notReached = new IllegalStateException("Unable to connect to 10.0.0.7:6380", refused);
        var outermost = new IllegalStateException("Unable to connect to Redis", notReached);
        var log = new SettleFailureLog(lines::add, Duration.ofMillis(100));

        log.failed("tokens", "k", "first", outermost);
        log.failed("tokens", "k", "second", outermost);
        waitForLines(2);

        assertThat(lines).allSatisfy(line -> assertThat(line)
                .contains("Unable to connect to Redis", "10.0.0.7:6380", "ConnectException: Connection refused")
                .doesNotContain("\n"));
    }

    @Test
    void causesThatGoInCirclesEnd() {
        var one = new IllegalStateException("one\nof two lines");
        one.initCause(new IllegalStateException("two", one));

        new SettleFailureLog(lines::add, Duration.ofMinutes(1)).failed("tokens", "k", "r", one);

        assertThat(lines).singleElement().asString().contains("one of two lines", "two").hasSizeLessThan(1_000);
    }

    @Test
    void thousandsOfFailuresAreSummedUpInOneLineAnInterval() {
        var log = new SettleFailureLog(lines::add, Duration.ofMillis(500));

        IntStream.range(0, 3_000).parallel().forEach(i -> log.failed(i % 3 == 0 ? "tokens" : "concurrency_slot", "k", "r" + i, DOWN));

        waitForLines(2);
        String summed = String.join("\n", lines.subList(1, lines.size()));
        assertThat(lines).hasSizeLessThan(20);
        assertThat(summed).contains("tokens").contains("concurrency_slot").contains("connection refused");
        waitForQuiet();
        assertThat(lines.stream().skip(1).mapToLong(SettleFailureLogTest::failuresIn).sum()).isEqualTo(2_999);
    }

    @Test
    void aSummaryBeginsTheNextInterval() {
        var log = new SettleFailureLog(lines::add, Duration.ofSeconds(2));
        log.failed("tokens", "k", "first", DOWN);
        log.failed("tokens", "k", "second", DOWN);
        waitForLines(2);

        log.failed("tokens", "k", "third", DOWN);

        assertThat(lines).as("the third waits for the end of it").hasSize(2);
    }

    @Test
    void afterAnIntervalWithoutFailuresTheNextIsLoggedAtOnceAgain() {
        var log = new SettleFailureLog(lines::add, Duration.ofMillis(50));
        log.failed("tokens", "k", "first", DOWN);
        pause(Duration.ofMillis(500));
        assertThat(lines).as("no summary of nothing").hasSize(1);

        log.failed("tokens", "k", "much-later", DOWN);

        assertThat(lines).hasSize(2);
        assertThat(lines.getLast()).contains("much-later");
    }

    private static long failuresIn(String line) {
        return java.util.regex.Pattern.compile("(\\d+) (?:tokens|concurrency_slot)").matcher(line).results()
                .mapToLong(found -> Long.parseLong(found.group(1))).sum();
    }

    private void waitForLines(int count) {
        while (lines.size() < count) {
            pause(Duration.ofMillis(10));
        }
    }

    private void waitForQuiet() {
        int before;
        do {
            before = lines.size();
            pause(Duration.ofMillis(1_200));
        } while (lines.size() > before);
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
