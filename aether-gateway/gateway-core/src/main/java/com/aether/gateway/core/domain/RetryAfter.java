package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * How long a provider asked its caller to wait before the next request,
 * as an HTTP {@code Retry-After} header states it: a number of seconds
 * or a date.
 *
 * <p>A hint is advice. One that cannot be read, that is not in the
 * future, or that is more than {@link #LONGEST} away is ignored as if
 * the provider had sent none; it is never an error.
 */
public final class RetryAfter {

    /** A longer wait than this is taken for a mistake, not for advice. */
    public static final Duration LONGEST = Duration.ofHours(24);

    private static final Pattern NUMBER = Pattern.compile("\\d{1,18}(\\.\\d{1,9})?");
    private static final BigDecimal NANOS_IN_A_SECOND = BigDecimal.valueOf(1_000_000_000);
    private static final BigDecimal NANOS_IN_A_MILLISECOND = BigDecimal.valueOf(1_000_000);
    private static final BigDecimal LONGEST_IN_NANOS = BigDecimal.valueOf(LONGEST.toNanos());

    /** The three forms of a date in HTTP, the current one first. */
    private static final List<DateTimeFormatter> HTTP_DATES = List.of(
            DateTimeFormatter.RFC_1123_DATE_TIME,
            DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss zzz", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("EEE MMM ppd HH:mm:ss yyyy", Locale.ENGLISH).withZone(ZoneOffset.UTC));

    private RetryAfter() {
    }

    /** The wait a {@code Retry-After} header asks for, empty when there is none to honour. */
    public static Optional<Duration> parse(String header, Instant now) {
        if (header == null || header.isBlank()) {
            return Optional.empty();
        }
        String text = header.trim();
        return NUMBER.matcher(text).matches()
                ? wait(text, NANOS_IN_A_SECOND)
                : date(text).flatMap(date -> until(date, now));
    }

    /** The wait stated by a header that counts milliseconds, such as {@code retry-after-ms}. */
    public static Optional<Duration> parseMillis(String header) {
        return header == null || !NUMBER.matcher(header.trim()).matches()
                ? Optional.empty()
                : wait(header.trim(), NANOS_IN_A_MILLISECOND);
    }

    /** The wait until {@code moment}, empty when it has passed or is too far away to be meant. */
    public static Optional<Duration> until(Instant moment, Instant now) {
        return moment.isAfter(now.plus(LONGEST)) ? Optional.empty() : usable(Optional.of(Duration.between(now, moment)));
    }

    /** The hint itself when it can be honoured: longer than zero and at most {@link #LONGEST}. */
    public static Optional<Duration> usable(Optional<Duration> hint) {
        return hint == null
                ? Optional.empty()
                : hint.filter(wait -> wait.isPositive() && wait.compareTo(LONGEST) <= 0);
    }

    /** The hint of a failure with this code. A refused key has none: waiting does not make it valid. */
    static Optional<Duration> usable(String errorCode, Optional<Duration> hint) {
        return UpstreamFailure.AUTH_FAILED.equals(errorCode) ? Optional.empty() : usable(hint);
    }

    /** This wait as a {@code Retry-After} header: whole seconds, rounded up so that nobody comes back too early. */
    public static String headerValue(Duration wait) {
        return String.valueOf(Math.max(1, wait.plusNanos(999_999_999).toSeconds()));
    }

    private static Optional<Duration> wait(String number, BigDecimal nanosInAUnit) {
        BigDecimal nanos = new BigDecimal(number).multiply(nanosInAUnit);
        return nanos.compareTo(LONGEST_IN_NANOS) > 0
                ? Optional.empty()
                : usable(Optional.of(Duration.ofNanos(nanos.setScale(0, RoundingMode.CEILING).longValueExact())));
    }

    private static Optional<Instant> date(String text) {
        return HTTP_DATES.stream().flatMap(format -> read(text, format).stream()).findFirst();
    }

    private static Optional<Instant> read(String text, DateTimeFormatter format) {
        try {
            return Optional.of(format.parse(text, Instant::from));
        } catch (DateTimeException notInThisForm) {
            return Optional.empty();
        }
    }
}
