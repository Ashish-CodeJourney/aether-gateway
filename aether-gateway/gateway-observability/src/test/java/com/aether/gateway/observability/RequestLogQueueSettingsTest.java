package com.aether.gateway.observability;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestLogQueueSettingsTest {

    @ParameterizedTest
    @CsvSource({
            "0, 1, 0s, 1s, aether.request-log.queue-capacity must be from 1 to 10000000",
            "10000001, 1, 0s, 1s, aether.request-log.queue-capacity must be from 1 to 10000000",
            "10, 0, 0s, 1s, aether.request-log.batch-size must be from 1 to 2000",
            "10, 2001, 0s, 1s, aether.request-log.batch-size must be from 1 to 2000",
            "10, 1, -1s, 1s, aether.request-log.flush-interval must be from 0s to 1m",
            "10, 1, 61s, 1s, aether.request-log.flush-interval must be from 0s to 1m",
            "10, 1, 0s, 0s, aether.request-log.shutdown-wait must be longer than zero",
            "10, 1, 0s, -1s, aether.request-log.shutdown-wait must be longer than zero"})
    void aValueThatCannotWorkIsRefusedByName(int capacity, int batch, String flush, String wait, String message) {
        assertThatThrownBy(() -> new RequestLogQueueSettings(capacity, batch, Duration.parse("PT" + flush), Duration.parse("PT" + wait)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith(message);
    }

    @Test
    void theLimitsThemselvesAreAccepted() {
        assertThatCode(() -> new RequestLogQueueSettings(1, 1, Duration.ZERO, Duration.ofNanos(1))).doesNotThrowAnyException();
        assertThatCode(() -> new RequestLogQueueSettings(10_000_000, 2_000, Duration.ofMinutes(1), Duration.ofDays(1))).doesNotThrowAnyException();
    }

    @Test
    void aWaitOfMoreThanADayCountsAsADay() {
        assertThat(new RequestLogQueueSettings(1, 1, Duration.ZERO, Duration.ofSeconds(Long.MAX_VALUE)).shutdownWait())
                .isEqualTo(Duration.ofDays(1));
    }
}
