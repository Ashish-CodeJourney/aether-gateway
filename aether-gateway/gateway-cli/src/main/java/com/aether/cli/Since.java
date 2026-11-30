package com.aether.cli;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Since {

    private static final Pattern RELATIVE = Pattern.compile("(\\d+)([dhm])");
    private static final Map<String, LongFunction<Duration>> UNITS = Map.of(
            "d", Duration::ofDays,
            "h", Duration::ofHours,
            "m", Duration::ofMinutes);

    private Since() {
    }

    static Optional<Instant> parse(String text, Instant now) {
        Matcher relative = RELATIVE.matcher(text);
        if (relative.matches()) {
            return Optional.of(now.minus(UNITS.get(relative.group(2)).apply(Long.parseLong(relative.group(1)))));
        }
        return absolute(text);
    }

    private static Optional<Instant> absolute(String text) {
        try {
            return Optional.of(Instant.parse(text));
        } catch (DateTimeParseException notAnInstant) {
            try {
                return Optional.of(LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant());
            } catch (DateTimeParseException notADate) {
                return Optional.empty();
            }
        }
    }
}
