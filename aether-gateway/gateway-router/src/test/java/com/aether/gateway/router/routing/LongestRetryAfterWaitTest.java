package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@code aether.routing.retry-after.max-wait}, read as the timeout settings are, except that zero is allowed. */
class LongestRetryAfterWaitTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void isTenSecondsWhenNotSet(String written) {
        assertThat(LongestRetryAfterWait.of(written)).isEqualTo(Duration.ofSeconds(10));
    }

    @ParameterizedTest
    @CsvSource({"400ms,PT0.4S", "30s,PT30S", "2m,PT2M", "1h,PT1H", "PT15S,PT15S", "0s,PT0S"})
    void isWrittenWithAUnitOrAsIso8601(String written, Duration wait) {
        assertThat(LongestRetryAfterWait.of(written)).isEqualTo(wait);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1s", "61m", "PT2H", "99999999999999h"})
    void isAtMostAnHourAndNeverNegative(String written) {
        assertThatThrownBy(() -> LongestRetryAfterWait.of(written))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.retry-after.max-wait")
                .hasMessageContaining("from 0s to 1h")
                .hasMessageContaining(written);
    }

    @Test
    void isRefusedWithoutAUnit() {
        assertThatThrownBy(() -> LongestRetryAfterWait.of("10"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.retry-after.max-wait")
                .hasMessageContaining("unit");
    }
}
