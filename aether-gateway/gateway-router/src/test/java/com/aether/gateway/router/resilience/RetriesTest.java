package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.TimeoutBudget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Requests that failed together and were told the same wait do not all come back in the same instant. */
class RetriesTest {

    private static final Retries RETRIES = new Retries(new RetryRules(new RetryBackoff(0, 0), 1, Duration.ofMinutes(1)), new Random(7), true);

    private static List<Duration> waitsFor(Duration asked) {
        return IntStream.range(0, 500)
                .mapToObj(request -> RETRIES.waitBeforeAnotherTry(1, true, Optional.of(asked), new TimeoutBudget(Duration.ofHours(1))).orElseThrow())
                .toList();
    }

    @ParameterizedTest
    @CsvSource({"PT2S, PT2.2S", "PT60S, PT61S"})
    void aWaitTheProviderAskedForIsNeverShortenedAndStretchedByATenthAtMostASecond(Duration asked, Duration longest) {
        List<Duration> waits = waitsFor(asked);

        assertThat(waits).allSatisfy(wait -> assertThat(wait).isBetween(asked, longest));
        assertThat(waits).anySatisfy(wait -> assertThat(wait).isGreaterThan(asked.plus(longest.minus(asked).dividedBy(2))));
        assertThat(waits.stream().distinct().count()).isGreaterThan(100);
    }

    @Test
    void theStretchIsPartOfTheTimeTheRequestSpends() {
        TimeoutBudget budget = new TimeoutBudget(Duration.ofSeconds(10));

        Duration wait = RETRIES.waitBeforeAnotherTry(1, true, Optional.of(Duration.ofSeconds(5)), budget).orElseThrow();

        assertThat(budget.remaining()).isEqualTo(Duration.ofSeconds(10).minus(wait));
    }
}
