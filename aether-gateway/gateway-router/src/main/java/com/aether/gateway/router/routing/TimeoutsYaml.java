package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Issue #193: reads the {@code timeouts:} block of a provider or a chain
 * route in routing.yaml. Everything wrong with a block - an unknown
 * limit, one that belongs to the other kind of entry, a value that is
 * not a duration or is out of range - is an error naming the entry, the
 * limit and the value, raised when the file is loaded so that a reload
 * with a mistake in it is refused and the previous limits keep serving.
 */
final class TimeoutsYaml {

    private static final List<UpstreamLimit> OF_A_PROVIDER =
            List.of(UpstreamLimit.CONNECT, UpstreamLimit.RESPONSE, UpstreamLimit.FIRST_CHUNK, UpstreamLimit.STREAM_IDLE);
    private static final List<UpstreamLimit> OF_A_ROUTE =
            List.of(UpstreamLimit.REQUEST, UpstreamLimit.RESPONSE, UpstreamLimit.FIRST_CHUNK, UpstreamLimit.STREAM_IDLE);
    private static final Pattern NUMBER_WITH_UNIT = Pattern.compile("(-?\\d+(?:\\.\\d+)?)(ms|s|m|h)");
    private static final String HOW_TO_WRITE_ONE =
            "write a number with a unit, such as 400ms, 30s, 2m or 1h, or an ISO-8601 duration such as PT30S";

    private TimeoutsYaml() {
    }

    static TimeoutOverrides ofProvider(String name, Object block) {
        return parse("Provider '" + name + "'", block, OF_A_PROVIDER,
                Map.of(UpstreamLimit.REQUEST, "the limit on a whole request belongs to a route"));
    }

    static TimeoutOverrides ofRoute(String alias, Object block) {
        return parse("Route '" + alias + "'", block, OF_A_ROUTE,
                Map.of(UpstreamLimit.CONNECT, "the limit on opening a connection belongs to a provider"));
    }

    static void refuseOnARouteWithoutAChain(String alias, Object block) {
        if (block != null) {
            throw new IllegalArgumentException("Route '" + alias
                    + "' sets timeouts, but only chain routes have them: set them on the routes it chooses between");
        }
    }

    private static TimeoutOverrides parse(String owner, Object block, List<UpstreamLimit> allowed, Map<UpstreamLimit, String> belongsElsewhere) {
        if (block == null) {
            return TimeoutOverrides.NONE;
        }
        if (!(block instanceof Map<?, ?> entries)) {
            throw new IllegalArgumentException(owner + " has a timeouts block that is not a map of limits to durations");
        }
        Map<UpstreamLimit, Duration> limits = new EnumMap<>(UpstreamLimit.class);
        entries.forEach((key, value) -> {
            UpstreamLimit limit = limitNamed(owner, String.valueOf(key), allowed, belongsElsewhere);
            limits.put(limit, duration(owner, limit, value));
        });
        try {
            return TimeoutOverrides.of(limits);
        } catch (IllegalArgumentException outOfRange) {
            throw new IllegalArgumentException(owner + ": " + outOfRange.getMessage(), outOfRange);
        }
    }

    private static UpstreamLimit limitNamed(String owner, String key, List<UpstreamLimit> allowed, Map<UpstreamLimit, String> belongsElsewhere) {
        String wanted = key.replace("_", "").toLowerCase(Locale.ROOT);
        UpstreamLimit limit = List.of(UpstreamLimit.values()).stream()
                .filter(candidate -> candidate.key().toLowerCase(Locale.ROOT).equals(wanted))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(owner + " has unknown timeouts." + key + " (expected one of "
                        + allowed.stream().map(UpstreamLimit::key).collect(Collectors.joining(", ")) + ")"));
        if (belongsElsewhere.containsKey(limit)) {
            throw new IllegalArgumentException(owner + " cannot set timeouts." + limit.key() + ": " + belongsElsewhere.get(limit));
        }
        return limit;
    }

    private static Duration duration(String owner, UpstreamLimit limit, Object written) {
        String text = String.valueOf(written).trim();
        Matcher number = NUMBER_WITH_UNIT.matcher(text);
        if (written instanceof String && number.matches()) {
            return Duration.ofNanos(new BigDecimal(number.group(1)).multiply(nanosIn(number.group(2))).longValue());
        }
        if (written instanceof String && text.toUpperCase(Locale.ROOT).startsWith("P")) {
            try {
                return Duration.parse(text);
            } catch (DateTimeParseException notIso) {
                throw notADuration(owner, limit, text, notIso);
            }
        }
        throw notADuration(owner, limit, text, null);
    }

    private static BigDecimal nanosIn(String unit) {
        return BigDecimal.valueOf(switch (unit) {
            case "ms" -> Duration.ofMillis(1).toNanos();
            case "s" -> Duration.ofSeconds(1).toNanos();
            case "m" -> Duration.ofMinutes(1).toNanos();
            default -> Duration.ofHours(1).toNanos();
        });
    }

    private static IllegalArgumentException notADuration(String owner, UpstreamLimit limit, String text, Exception cause) {
        return new IllegalArgumentException(owner + ": timeouts." + limit.key() + " is '" + text
                + "', which is not a duration with a unit; " + HOW_TO_WRITE_ONE, cause);
    }
}
