package com.aether.cli;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class SinceTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    @Test
    void parsesRelativeDaysHoursAndMinutes() {
        assertThat(Since.parse("2d", NOW)).hasValue(Instant.parse("2026-11-28T12:00:00Z"));
        assertThat(Since.parse("3h", NOW)).hasValue(Instant.parse("2026-11-30T09:00:00Z"));
        assertThat(Since.parse("15m", NOW)).hasValue(Instant.parse("2026-11-30T11:45:00Z"));
    }

    @Test
    void parsesAbsoluteInstantsAndDates() {
        assertThat(Since.parse("2026-11-01T08:30:00Z", NOW)).hasValue(Instant.parse("2026-11-01T08:30:00Z"));
        assertThat(Since.parse("2026-11-01", NOW)).hasValue(Instant.parse("2026-11-01T00:00:00Z"));
    }

    @Test
    void rejectsAnythingElse() {
        assertThat(Since.parse("yesterday", NOW)).isEqualTo(Optional.empty());
        assertThat(Since.parse("5w", NOW)).isEmpty();
        assertThat(Since.parse("d", NOW)).isEmpty();
    }
}
