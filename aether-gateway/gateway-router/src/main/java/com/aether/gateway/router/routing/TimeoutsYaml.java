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
 * Reads the {@code timeouts:} block of a provider or a chain route in
 * routing.yaml, and any one duration written the way that block writes
 * them. Everything wrong with a block - an unknown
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
    private static final String AT_MOST = UpstreamLimit.LONGEST.toHours() + "h";
    private static final String HOW_TO_WRITE_ONE =
            "write a number with a unit, such as 400ms, 30s, 2m or 1h, or an ISO-8601 duration such as PT30S";

    private TimeoutsYaml() {
    }

    private static final BigDecimal MOST_NANOSECONDS_A_DURATION_IS_READ_AS = BigDecimal.valueOf(Long.MAX_VALUE);
    private static final String FOR_THE_WHOLE_GATEWAY = "the limit on a batch transfer is set for the whole gateway, with "
            + GlobalTimeouts.propertyOf(UpstreamLimit.BATCH_TRANSFER);

    static TimeoutOverrides ofProvider(String name, Object block) {
        return parse("Provider '" + name + "'", block, OF_A_PROVIDER,
                Map.of(UpstreamLimit.REQUEST, "the limit on a whole request belongs to a route",
                        UpstreamLimit.BATCH_TRANSFER, FOR_THE_WHOLE_GATEWAY));
    }

    static TimeoutOverrides ofRoute(String alias, Object block) {
        return parse("Route '" + alias + "'", block, OF_A_ROUTE,
                Map.of(UpstreamLimit.CONNECT, "the limit on opening a connection belongs to a provider",
                        UpstreamLimit.BATCH_TRANSFER, FOR_THE_WHOLE_GATEWAY));
    }

    static void refuseOnARouteWithoutAChain(String alias, Object block) {
        if (block != null) {
            throw new RoutingConfigurationException("Route '" + alias
                    + "' sets timeouts, but only chain routes have them: set them on the routes it chooses between");
        }
    }

    private static TimeoutOverrides parse(String owner, Object block, List<UpstreamLimit> allowed, Map<UpstreamLimit, String> belongsElsewhere) {
        if (block == null) {
            return TimeoutOverrides.NONE;
        }
        if (!(block instanceof Map<?, ?> entries)) {
            throw new RoutingConfigurationException(owner + " has a timeouts block that is not a map of limits to durations");
        }
        Map<UpstreamLimit, Duration> limits = new EnumMap<>(UpstreamLimit.class);
        entries.forEach((key, value) -> {
            UpstreamLimit limit = limitNamed(owner, String.valueOf(key), allowed, belongsElsewhere);
            limits.put(limit, duration(owner + ": timeouts." + limit.key(), value));
        });
        try {
            return TimeoutOverrides.of(limits);
        } catch (IllegalArgumentException outOfRange) {
            throw new RoutingConfigurationException(owner + ": " + outOfRange.getMessage());
        }
    }

    private static UpstreamLimit limitNamed(String owner, String key, List<UpstreamLimit> allowed, Map<UpstreamLimit, String> belongsElsewhere) {
        String wanted = key.replace("_", "").toLowerCase(Locale.ROOT);
        UpstreamLimit limit = List.of(UpstreamLimit.values()).stream()
                .filter(candidate -> candidate.key().toLowerCase(Locale.ROOT).equals(wanted))
                .findFirst()
                .orElseThrow(() -> new RoutingConfigurationException(owner + " has unknown timeouts." + key + " (expected one of "
                        + allowed.stream().map(UpstreamLimit::key).collect(Collectors.joining(", ")) + ")"));
        if (belongsElsewhere.containsKey(limit)) {
            throw new RoutingConfigurationException(owner + " cannot set timeouts." + limit.key() + ": " + belongsElsewhere.get(limit));
        }
        return limit;
    }

    /**
     * The duration a setting is written as: a number with a unit, or an
     * ISO-8601 duration. A number without a unit is refused, because its
     * unit would be anyone's guess.
     *
     * @param setting the setting as an error should name it, such as {@code Provider 'openai': timeouts.response}
     */
    static Duration duration(String setting, Object written) {
        return duration(setting, written, "longer than zero and at most " + AT_MOST);
    }

    /** As {@link #duration(String, Object)}, for a setting whose {@code allowed} range is another one. */
    static Duration duration(String setting, Object written, String allowed) {
        String text = String.valueOf(written).trim();
        Matcher number = NUMBER_WITH_UNIT.matcher(text);
        if (written instanceof String && number.matches()) {
            BigDecimal nanos = new BigDecimal(number.group(1)).multiply(nanosIn(number.group(2)));
            if (nanos.abs().compareTo(MOST_NANOSECONDS_A_DURATION_IS_READ_AS) > 0) {
                throw new RoutingConfigurationException(setting + " must be " + allowed + ", but is " + text);
            }
            return Duration.ofNanos(nanos.longValue());
        }
        if (written instanceof String && text.toUpperCase(Locale.ROOT).startsWith("P")) {
            try {
                return Duration.parse(text);
            } catch (DateTimeParseException notIso) {
                throw notADuration(setting, text);
            }
        }
        throw notADuration(setting, text);
    }

    private static BigDecimal nanosIn(String unit) {
        return BigDecimal.valueOf(switch (unit) {
            case "ms" -> Duration.ofMillis(1).toNanos();
            case "s" -> Duration.ofSeconds(1).toNanos();
            case "m" -> Duration.ofMinutes(1).toNanos();
            default -> Duration.ofHours(1).toNanos();
        });
    }

    private static RoutingConfigurationException notADuration(String setting, String text) {
        return new RoutingConfigurationException(setting + " is '" + text
                + "', which is not a duration with a unit; " + HOW_TO_WRITE_ONE);
    }
}
