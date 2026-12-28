package com.aether.gateway.providers;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class RetryHintsTest {

    private static final Instant NOW = Instant.parse("2026-01-05T10:00:00Z");

    private static Optional<Duration> hint(String body, String... namesAndValues) {
        return hintOf(429, body, namesAndValues);
    }

    private static Optional<Duration> hintOf(int status, String body, String... namesAndValues) {
        HttpHeaders headers = new HttpHeaders();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            headers.add(namesAndValues[i], namesAndValues[i + 1]);
        }
        return RetryHints.in(status, headers, body, NOW);
    }

    private static String retryInfo(String delay) {
        return "{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.RetryInfo\",\"retryDelay\":\"" + delay + "\"}]}}";
    }

    /** OpenRouter sends the reset time to say when a limit resets, which is a wait only for a request that hit the limit. */
    @ParameterizedTest
    @ValueSource(ints = {408, 500, 502, 503, 504, 529})
    void aResetTimeIsAWaitOnlyForARequestThatWasRateLimited(int status) {
        String inAMinute = String.valueOf(NOW.plusSeconds(60).toEpochMilli());

        assertThat(hintOf(status, "", "X-RateLimit-Reset", inAMinute)).isEmpty();
        assertThat(hintOf(429, "", "X-RateLimit-Reset", inAMinute)).contains(Duration.ofSeconds(60));
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 503, 529})
    void anExplicitWaitCountsWhateverTheFailure(int status) {
        assertThat(hintOf(status, "", "Retry-After", "5")).contains(Duration.ofSeconds(5));
        assertThat(hintOf(status, retryInfo("5s"))).contains(Duration.ofSeconds(5));
    }

    /** The provider's clock may differ from the gateway's; the length of the wait is what it said, not when it ends here. */
    @ParameterizedTest
    @ValueSource(strings = {"Mon, 05 Jan 2026 09:00:00 GMT", "Mon, 05 Jan 2026 11:00:00 GMT", "Mon, 05 Jan 2026 10:00:00 GMT"})
    void aDateIsMeasuredFromTheDateOfTheResponse(String providersNow) {
        Instant now = Instant.from(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.parse(providersNow));
        String halfAMinuteLater = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(now.plusSeconds(30).atOffset(java.time.ZoneOffset.UTC));

        assertThat(hint("", "Date", providersNow, "Retry-After", halfAMinuteLater)).contains(Duration.ofSeconds(30));
        assertThat(hint("", "Date", providersNow, "X-RateLimit-Reset", String.valueOf(now.plusSeconds(30).toEpochMilli())))
                .contains(Duration.ofSeconds(30));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "yesterday"})
    void withoutAReadableDateOfTheResponseTheGatewaysClockIsUsed(String date) {
        assertThat(hint("", "Date", date, "Retry-After", "Mon, 05 Jan 2026 10:00:30 GMT")).contains(Duration.ofSeconds(30));
    }

    @Test
    void theMillisecondHeadersAreMoreExactThanRetryAfterAndWin() {
        assertThat(hint("", "Retry-After", "2", "retry-after-ms", "1250")).contains(Duration.ofMillis(1250));
        assertThat(hint("", "Retry-After", "2", "x-amz-retry-after", "1250")).contains(Duration.ofMillis(1250));
    }

    @Test
    void anUnreadableHintGivesWayToTheNextReadableOne() {
        assertThat(hint(retryInfo("3s"), "retry-after-ms", "x", "Retry-After", "later")).contains(Duration.ofSeconds(3));
    }

    @Test
    void readsAFractionOfASecondInRetryInfoAndAnErrorSentAsAnArray() {
        assertThat(hint(retryInfo("1.5s"))).contains(Duration.ofMillis(1500));
        assertThat(hint("[" + retryInfo("34s") + "]")).contains(Duration.ofSeconds(34));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "null", "[]", "not json RetryInfo", "{\"error\":\"RetryInfo\"}", "{\"error\":{\"details\":\"RetryInfo\"}}",
            "{\"error\":{\"details\":[\"RetryInfo\"]}}",
            "{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.RetryInfo\"}]}}",
            "{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.RetryInfo\",\"retryDelay\":{}}]}}"})
    void aBodyWithoutAReadableRetryInfoGivesNoHint(String body) {
        assertThat(hint(body)).isEmpty();
    }

    @Test
    void aDelayWithoutItsUnitOrNegativeIsIgnored() {
        assertThat(hint(retryInfo("5"))).isEmpty();
        assertThat(hint(retryInfo("-5s"))).isEmpty();
    }

    /** Other providers put a count of seconds, or a time in seconds, in a header of this name. */
    @ParameterizedTest
    @ValueSource(strings = {"30", "1767607230", "30s", "2026-01-05T10:00:30Z"})
    void aResetHeaderThatIsNotATimeInMillisecondsIsNotGuessedAt(String reset) {
        assertThat(hint("", "X-RateLimit-Reset", reset)).isEmpty();
    }

    @Test
    void aResetTimeInMillisecondsIsUsedOnlyWithoutARetryAfter() {
        String inHalfAMinute = String.valueOf(NOW.plusSeconds(30).toEpochMilli());

        assertThat(hint("", "X-RateLimit-Reset", inHalfAMinute)).contains(Duration.ofSeconds(30));
        assertThat(hint("", "X-RateLimit-Reset", inHalfAMinute, "Retry-After", "5")).contains(Duration.ofSeconds(5));
    }
}
