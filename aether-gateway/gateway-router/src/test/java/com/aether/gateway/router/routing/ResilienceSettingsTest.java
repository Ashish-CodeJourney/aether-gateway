package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.RetryBackoff;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Retries, circuit breakers and bulkheads are set by properties that the
 * gateway and the Spring Boot starter read through this one class, so
 * that they have the same names, defaults, grammar and errors in both.
 */
class ResilienceSettingsTest {

    /** Always draws the longest wait. */
    private static final Random LONGEST = new Random() {
        @Override
        public double nextDouble() {
            return 1.0;
        }
    };

    private static ResilienceSettings with(String property, String value) {
        return with(Map.of(property, value));
    }

    private static ResilienceSettings with(Map<String, String> properties) {
        return ResilienceSettings.of(setting -> properties.get(setting.property()));
    }

    /** The values both had before they could be set. */
    @Test
    void withNothingSetTheDefaultsAreTheValuesThatUsedToBeFixed() {
        ResilienceSettings defaults = ResilienceSettings.of(setting -> null);

        assertThat(defaults).isEqualTo(new ResilienceSettings(1, Duration.ofMillis(30), Duration.ofSeconds(2),
                5, 3, 50, Duration.ofSeconds(5), 2, 50, Duration.ofSeconds(10)));
        assertThat(ResilienceSettings.of(setting -> " ")).isEqualTo(defaults);
        assertThat(ResilienceSettings.DEFAULTS).isEqualTo(defaults);
    }

    @Test
    void everySettingIsReadFromItsProperty() {
        ResilienceSettings settings = with(Map.ofEntries(
                Map.entry("aether.routing.retries.per-provider", "3"),
                Map.entry("aether.routing.retries.backoff-base", "200ms"),
                Map.entry("aether.routing.retries.backoff-max", "PT10S"),
                Map.entry("aether.routing.circuit-breaker.window", "20"),
                Map.entry("aether.routing.circuit-breaker.minimum-calls", "10"),
                Map.entry("aether.routing.circuit-breaker.failure-rate", "75"),
                Map.entry("aether.routing.circuit-breaker.open-time", "1m"),
                Map.entry("aether.routing.circuit-breaker.half-open-calls", "4"),
                Map.entry("aether.routing.bulkhead.max-concurrent-calls", "200"),
                Map.entry("aether.routing.retry-after.max-wait", "30s")));

        assertThat(settings).isEqualTo(new ResilienceSettings(3, Duration.ofMillis(200), Duration.ofSeconds(10),
                20, 10, 75, Duration.ofMinutes(1), 4, 200, Duration.ofSeconds(30)));
    }

    @Test
    void theSettingsReachTheBreakersBulkheadsAndWaits() {
        ResilienceSettings settings = new ResilienceSettings(3, Duration.ofMillis(200), Duration.ofSeconds(1),
                20, 10, 75, Duration.ofMinutes(1), 4, 200, Duration.ZERO);

        CircuitBreakerConfig breaker = settings.circuitBreakers().circuitBreaker("p:m").getCircuitBreakerConfig();
        assertThat(breaker.getSlidingWindowSize()).isEqualTo(20);
        assertThat(breaker.getMinimumNumberOfCalls()).isEqualTo(10);
        assertThat(breaker.getFailureRateThreshold()).isEqualTo(75f);
        assertThat(breaker.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(60_000L);
        assertThat(breaker.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(4);

        BulkheadConfig bulkhead = settings.bulkheads().bulkhead("p").getBulkheadConfig();
        assertThat(bulkhead.getMaxConcurrentCalls()).isEqualTo(200);
        assertThat(bulkhead.getMaxWaitDuration()).isZero();

        RetryBackoff backoff = settings.backoff();
        assertThat(backoff.delayMillis(1, LONGEST)).isEqualTo(400);
        assertThat(backoff.delayMillis(5, LONGEST)).isEqualTo(1_000);
    }

    @ParameterizedTest
    @CsvSource({
            "retries.per-provider,-1,a whole number from 0 to 10",
            "retries.per-provider,11,a whole number from 0 to 10",
            "retries.per-provider,often,a whole number from 0 to 10",
            "retries.per-provider,99999999999,a whole number from 0 to 10",
            "circuit-breaker.window,0,a whole number from 1 to 10000",
            "circuit-breaker.minimum-calls,0,a whole number from 1 to 10000",
            "circuit-breaker.failure-rate,0,a whole number from 1 to 100",
            "circuit-breaker.failure-rate,101,a whole number from 1 to 100",
            "circuit-breaker.failure-rate,0.5,a whole number from 1 to 100",
            "circuit-breaker.half-open-calls,0,a whole number from 1 to 10000",
            "bulkhead.max-concurrent-calls,0,a whole number from 1 to 100000"})
    void aNumberOutsideItsRangeIsRefusedNamingThePropertyAndTheRange(String setting, String value, String range) {
        assertThatThrownBy(() -> with("aether.routing." + setting, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing." + setting)
                .hasMessageContaining(range)
                .hasMessageContaining("'" + value + "'");
    }

    @ParameterizedTest
    @CsvSource({"retries.backoff-base,30", "retries.backoff-max,2000", "circuit-breaker.open-time,5", "circuit-breaker.open-time,soon", "retry-after.max-wait,10"})
    void aDurationWithoutAUnitIsRefusedAsTheTimeoutsRefuseIt(String setting, String value) {
        assertThatThrownBy(() -> with("aether.routing." + setting, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing." + setting)
                .hasMessageContaining("'" + value + "'")
                .hasMessageContaining("unit");
    }

    @ParameterizedTest
    @CsvSource({
            "retries.backoff-base,-1s,'0s, or from 1ms to 1h'",
            "retries.backoff-base,0.4ms,'0s, or from 1ms to 1h'",
            "retries.backoff-max,PT0.0009S,'0s, or from 1ms to 1h'",
            "retries.backoff-max,2h,'0s, or from 1ms to 1h'",
            "retry-after.max-wait,-1s,'0s, or from 1ms to 1h'",
            "retry-after.max-wait,61m,'0s, or from 1ms to 1h'",
            "circuit-breaker.open-time,0s,from 1ms to 1h",
            "circuit-breaker.open-time,0.0001ms,from 1ms to 1h",
            "circuit-breaker.open-time,2h,from 1ms to 1h"})
    void aDurationOutsideItsRangeIsRefusedNamingTheProperty(String setting, String value, String range) {
        assertThatThrownBy(() -> with("aether.routing." + setting, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing." + setting)
                .hasMessageContaining(range);
    }

    @Test
    void oneMillisecondIsTheShortestTime() {
        ResilienceSettings settings = with(Map.of("aether.routing.retries.backoff-base", "1ms", "aether.routing.circuit-breaker.open-time", "1ms"));

        assertThat(settings.backoff().delayMillis(1, LONGEST)).isEqualTo(2);
        assertThat(settings.circuitBreakers().circuitBreaker("p:m").getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(1L);
    }

    @Test
    void waitingBetweenRetriesCanBeTurnedOff() {
        ResilienceSettings settings = with(Map.of("aether.routing.retries.backoff-base", "0s", "aether.routing.retries.backoff-max", "0s"));

        assertThat(settings.backoff().delayMillis(3, LONGEST)).isZero();
    }

    @Test
    void waitingForAProviderThatAsksForItCanBeTurnedOff() {
        assertThat(with("aether.routing.retry-after.max-wait", "0s").maxRetryAfterWait()).isZero();
    }

    @Test
    void aBreakerThatCouldNeverSeeEnoughCallsIsRefused() {
        assertThatThrownBy(() -> with("aether.routing.circuit-breaker.minimum-calls", "6"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.circuit-breaker.minimum-calls (6)")
                .hasMessageContaining("aether.routing.circuit-breaker.window (5)");
    }

    @Test
    void aFirstWaitLongerThanTheLongestIsRefused() {
        assertThatThrownBy(() -> with("aether.routing.retries.backoff-base", "3s"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.retries.backoff-base (3s)")
                .hasMessageContaining("aether.routing.retries.backoff-max (2s)");
    }

    @Test
    void settingsMadeWithoutALongestWaitHaveTheDefaultOne() {
        ResilienceSettings defaults = ResilienceSettings.DEFAULTS;

        assertThat(new ResilienceSettings(defaults.retriesPerProvider(), defaults.backoffBase(), defaults.backoffMax(), defaults.breakerWindow(),
                defaults.breakerMinimumCalls(), defaults.breakerFailureRate(), defaults.breakerOpenTime(), defaults.breakerHalfOpenCalls(),
                defaults.maxConcurrentCalls())).isEqualTo(defaults);
    }
}
