package com.aether.gateway.quota.inmemory;

import com.aether.gateway.quota.inmemory.Reservations.Reservation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class ReservationsTest {

    private static final Instant START = Instant.parse("2026-11-30T19:00:00Z");

    private final Reservations reservations = new Reservations();

    private static Reservation madeAt(Instant instant) {
        return new Reservation(10, YearMonth.of(2026, 11), instant);
    }

    @Test
    void aReservationNobodyTakesIsDroppedAfterFortyDaysAndAYoungerOneIsNot() {
        reservations.add("k", "leaked", madeAt(START));
        reservations.add("k", "running", madeAt(START.plus(Duration.ofDays(5))));

        reservations.add("k", "new", madeAt(START.plus(Duration.ofDays(40))));

        assertThat(reservations.take("k", "leaked")).isEmpty();
        assertThat(reservations.take("k", "running")).isPresent();
    }

    @Test
    void untilThenItIsKept() {
        reservations.add("k", "slow", madeAt(START));

        reservations.add("k", "new", madeAt(START.plus(Duration.ofDays(40)).minusSeconds(1)));

        assertThat(reservations.take("k", "slow")).contains(madeAt(START));
    }
}
