package com.aether.gateway.live;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpendGuardTest {

    @Test
    void admits_requests_up_to_the_ceiling() {
        var guard = new SpendGuard(3);

        assertThatCode(() -> {
            guard.admit();
            guard.admit();
            guard.admit();
        }).doesNotThrowAnyException();
        assertThat(guard.requestsSent()).isEqualTo(3);
        assertThat(guard.exhausted()).isTrue();
        assertThat(guard.tripped()).isFalse();
    }

    @Test
    void refuses_the_request_that_would_exceed_the_ceiling_and_does_not_count_it_as_sent() {
        var guard = new SpendGuard(1);
        guard.admit();

        assertThatThrownBy(guard::admit)
                .isInstanceOf(SpendGuard.CeilingReached.class)
                .hasMessage("spend ceiling of 1 request(s) per run reached; raise AETHER_LIVE_MAX_REQUESTS to send more");
        assertThat(guard.requestsSent()).isEqualTo(1);
        assertThat(guard.tripped()).isTrue();
    }

    @Test
    void has_room_until_the_last_admitted_request() {
        var guard = new SpendGuard(2);

        guard.admit();

        assertThat(guard.exhausted()).isFalse();
    }

    @Test
    void the_ceiling_defaults_to_one_hundred_requests_and_is_read_from_the_environment() {
        assertThat(SpendGuard.fromEnv(LiveEnv.of(java.util.Map.of())).ceiling()).isEqualTo(100);
        assertThat(SpendGuard.fromEnv(LiveEnv.of(java.util.Map.of("AETHER_LIVE_MAX_REQUESTS", "12"))).ceiling()).isEqualTo(12);
    }

    @Test
    void a_ceiling_that_is_not_a_positive_number_is_refused_rather_than_treated_as_unlimited() {
        assertThatThrownBy(() -> SpendGuard.fromEnv(LiveEnv.of(java.util.Map.of("AETHER_LIVE_MAX_REQUESTS", "0"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AETHER_LIVE_MAX_REQUESTS");
        assertThatThrownBy(() -> SpendGuard.fromEnv(LiveEnv.of(java.util.Map.of("AETHER_LIVE_MAX_REQUESTS", "lots"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AETHER_LIVE_MAX_REQUESTS");
    }
}
