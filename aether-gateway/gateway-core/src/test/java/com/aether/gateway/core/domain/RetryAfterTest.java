package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class RetryAfterTest {

    private static final Instant NOW = Instant.parse("2026-01-05T10:00:00Z");

    @ParameterizedTest
    @CsvSource({"1,PT1S", "120,PT2M", "0.5,PT0.5S", "' 7 ',PT7S", "86400,PT24H"})
    void readsANumberOfSeconds(String header, Duration wait) {
        assertThat(RetryAfter.parse(header, NOW)).contains(wait);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mon, 05 Jan 2026 10:00:30 GMT",
            "Monday, 05-Jan-26 10:00:30 GMT",
            "Mon Jan  5 10:00:30 2026"})
    void readsEveryFormOfAnHttpDateAsTheTimeUntilIt(String header) {
        assertThat(RetryAfter.parse(header, NOW)).contains(Duration.ofSeconds(30));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", "  ", "soon", "-5", "0", "NaN", "1e3", "86401", "99999999999999999999999999", "5 seconds",
            "Mon, 05 Jan 2026 09:59:59 GMT", "Mon, 05 Jan 2026 10:00:00 GMT", "Wed, 07 Jan 2026 10:00:00 GMT", "Mon, 99 Jan 2026 10:00:30 GMT"})
    void ignoresAHintThatIsMalformedNotInTheFutureOrMoreThanADayAway(String header) {
        assertThat(RetryAfter.parse(header, NOW)).isEmpty();
    }

    @Test
    void readsANumberOfMilliseconds() {
        assertThat(RetryAfter.parseMillis("1500")).contains(Duration.ofMillis(1500));
        assertThat(RetryAfter.parseMillis("-1")).isEmpty();
        assertThat(RetryAfter.parseMillis("86400001")).isEmpty();
        assertThat(RetryAfter.parseMillis(null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"PT7S,7", "PT7.001S,8", "PT0.2S,1", "PT2M,120"})
    void writesAHeaderInWholeSecondsRoundedUp(Duration wait, String header) {
        assertThat(RetryAfter.headerValue(wait)).isEqualTo(header);
    }

    @Test
    void everyWayOfReportingAProviderFailureCarriesTheHint() {
        UpstreamFailure failure = UpstreamFailure.httpStatus(429, "slow down").withRetryAfter(Optional.of(Duration.ofSeconds(7)));

        assertThat(failure.asProviderError().retryAfter()).contains(Duration.ofSeconds(7));
        assertThat(failure.asStreamException().retryAfter()).contains(Duration.ofSeconds(7));
        assertThat(failure.asEmbeddingFailure().error().retryAfter()).contains(Duration.ofSeconds(7));
        assertThat(UpstreamFailure.from(failure.asStreamException())).isEqualTo(failure);
    }

    @Test
    void aFailureThatWasGivenNoHintHasNone() {
        assertThat(UpstreamFailure.httpStatus(429, "slow down").retryAfter()).isEmpty();
        assertThat(new ProviderResponse.ProviderError("provider_error", "x", 429, true).retryAfter()).isEmpty();
        assertThat(new ProviderStreamException(429, "provider_error", "x", true).retryAfter()).isEmpty();
        assertThat(AttemptOutcome.failed("provider_error").retryAfter()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT-1S", "PT0S", "PT24H0.001S"})
    void aHintAnAdapterMadeUpOutOfRangeIsDroppedNotRefused(Duration absurd) {
        Optional<Duration> hint = Optional.of(absurd);

        assertThat(UpstreamFailure.httpStatus(429, "x").withRetryAfter(hint).retryAfter()).isEmpty();
        assertThat(new ProviderResponse.ProviderError("provider_error", "x", 429, true).withRetryAfter(hint).retryAfter()).isEmpty();
        assertThat(new ProviderStreamException(429, "provider_error", "x", true, hint).retryAfter()).isEmpty();
    }
}
