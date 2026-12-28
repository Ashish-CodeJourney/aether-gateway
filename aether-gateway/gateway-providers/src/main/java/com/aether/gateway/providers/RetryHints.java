package com.aether.gateway.providers;

import com.aether.gateway.core.domain.RetryAfter;
import org.springframework.http.HttpHeaders;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * How long a provider's error response asks its caller to wait, in
 * every form a built-in provider documents. All of them are read
 * whichever provider answered, because the same model is reached through
 * proxies and compatible servers that pass such headers on:
 *
 * <ul>
 *   <li>{@code retry-after-ms}: milliseconds (Azure OpenAI, OpenAI);</li>
 *   <li>{@code x-amz-retry-after}: milliseconds (AWS services);</li>
 *   <li>{@code Retry-After}: seconds or a date (every provider that sends one);</li>
 *   <li>{@code google.rpc.RetryInfo} in the error body (Gemini, Vertex AI);</li>
 *   <li>{@code X-RateLimit-Reset} as a time in milliseconds (OpenRouter), on a 429 only.</li>
 * </ul>
 *
 * All but the last ask for a wait in so many words, so they count on any
 * failure that may pass. The last says when a limit resets, which a
 * provider may also mention when it failed for another reason; it is a
 * wait only for a request that hit the limit.
 *
 * <p>A date is measured from the {@code Date} of the same response when
 * it has one, since the provider's clock may differ from this one.
 *
 * The first readable one wins, in that order. The other headers that say
 * when a limit resets ({@code x-ratelimit-reset-requests},
 * {@code anthropic-ratelimit-tokens-reset}) are left alone: they state
 * when a limit is back to full, not when the next request may be made.
 */
final class RetryHints {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RETRY_INFO = "google.rpc.RetryInfo";
    private static final Pattern SECONDS = Pattern.compile("(\\d+(?:\\.\\d+)?)s");
    private static final Pattern EPOCH_MILLIS = Pattern.compile("\\d{13}");

    private static final int TOO_MANY_REQUESTS = 429;

    private RetryHints() {
    }

    static Optional<Duration> in(int status, HttpHeaders headers, String body, Instant gatewaysNow) {
        Instant now = dateOf(headers).orElse(gatewaysNow);
        return Stream.<Supplier<Optional<Duration>>>of(
                        () -> RetryAfter.parseMillis(headers.getFirst("retry-after-ms")),
                        () -> RetryAfter.parseMillis(headers.getFirst("x-amz-retry-after")),
                        () -> RetryAfter.parse(headers.getFirst(HttpHeaders.RETRY_AFTER), now),
                        () -> retryInfo(body, now),
                        () -> status == TOO_MANY_REQUESTS ? resetTime(headers.getFirst("X-RateLimit-Reset"), now) : Optional.empty())
                .flatMap(hint -> hint.get().stream())
                .findFirst();
    }

    private static Optional<Instant> dateOf(HttpHeaders headers) {
        try {
            long date = headers.getDate();
            return date < 0 ? Optional.empty() : Optional.of(Instant.ofEpochMilli(date));
        } catch (IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    private static Optional<Duration> resetTime(String header, Instant now) {
        return header != null && EPOCH_MILLIS.matcher(header.trim()).matches()
                ? RetryAfter.until(Instant.ofEpochMilli(Long.parseLong(header.trim())), now)
                : Optional.empty();
    }

    private static Optional<Duration> retryInfo(String body, Instant now) {
        if (body == null || !body.contains(RETRY_INFO)) {
            return Optional.empty();
        }
        try {
            JsonNode root = JSON.readTree(body);
            return (root.isArray() ? root.path(0) : root).path("error").path("details").valueStream()
                    .filter(detail -> detail.path("@type").asString("").endsWith(RETRY_INFO))
                    .map(detail -> SECONDS.matcher(detail.path("retryDelay").asString("")))
                    .filter(Matcher::matches)
                    .flatMap(delay -> RetryAfter.parse(delay.group(1), now).stream())
                    .findFirst();
        } catch (JacksonException notJson) {
            return Optional.empty();
        }
    }
}
