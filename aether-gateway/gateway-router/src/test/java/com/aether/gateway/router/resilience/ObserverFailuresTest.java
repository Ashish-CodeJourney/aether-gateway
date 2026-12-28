package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ProviderAttempt;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ObserverFailuresTest {

    private static final ProviderAttempt ATTEMPT = new ProviderAttempt("primary", "m", 1);

    private record Line(String text, Throwable stackTrace) {
    }

    private final AtomicLong now = new AtomicLong(-5);
    private final List<Line> lines = new ArrayList<>();
    private final ObserverFailures failures =
            new ObserverFailures("com.example.Mine", (text, stackTrace) -> lines.add(new Line(text, stackTrace)), now::get);

    private void fail(int times) {
        IntStream.range(0, times).forEach(i -> failures.failed(ATTEMPT, new IllegalStateException("broke")));
    }

    private void pass(Duration time) {
        now.addAndGet(time.toNanos());
    }

    @Test
    void theFirstFailureIsLoggedWithItsStackTraceAndSaysWhichObserverAndAttempt() {
        fail(1);

        assertThat(lines).singleElement().satisfies(line -> {
            assertThat(line.text()).contains("com.example.Mine", "'primary'", "the request is not affected");
            assertThat(line.stackTrace()).hasMessage("broke");
        });
    }

    @Test
    void laterFailuresAreCountedInAShortLineOnceAMinute() {
        fail(100);
        assertThat(lines).hasSize(1);

        pass(Duration.ofSeconds(59));
        fail(1);
        assertThat(lines).hasSize(1);

        pass(Duration.ofSeconds(1));
        fail(50);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1).stackTrace()).isNull();
        assertThat(lines.get(1).text()).contains("com.example.Mine", "101 more times", "broke");

        pass(Duration.ofHours(1));
        fail(1);
        assertThat(lines).hasSize(3);
        assertThat(lines.get(2).text()).contains("50 more times");
    }
}
