package com.aether.gateway.router.resilience;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A timeout's message names the limit as it is written in routing.yaml,
 * so that the value in the message can be copied into the file: one
 * number and one unit, the largest unit that states it exactly.
 */
class AttemptLimitTest {

    @ParameterizedTest
    @CsvSource({
            "PT0.25S, 250ms",
            "PT1.5S, 1500ms",
            "PT30S, 30s",
            "PT1M30S, 90s",
            "PT2M, 2m",
            "PT90M, 90m",
            "PT1H, 1h",
            "PT1H0M1S, 3601s",
            "PT0S, 0s",
    })
    void aLimitIsWrittenAsOneNumberWithOneUnit(Duration limit, String written) {
        assertThat(AttemptLimit.text(limit)).isEqualTo(written).matches("\\d+(ms|s|m|h)");
    }

    @ParameterizedTest
    @CsvSource({"PT0.0009S, 0ms", "PT0.9999S, 999ms"})
    void whatIsLeftOfARequestsTimeIsWrittenToTheMillisecond(Duration left, String written) {
        assertThat(AttemptLimit.text(left)).isEqualTo(written);
    }
}
