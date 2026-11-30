package com.aether.gateway.quota;

import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.port.SessionLimitsPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class SessionLimitsContract {

    protected abstract SessionLimitsPort limits();

    protected abstract String existingKeyId();

    @Test
    void aKeyWithNoConfiguredLimitsIsUncapped() {
        assertThat(limits().limitsFor(existingKeyId())).isEqualTo(SessionLimits.NONE);
    }

    @Test
    void configuredLimitsAreReturnedForThatKey() {
        String keyId = existingKeyId();
        var configured = new SessionLimits(new BigDecimal("2.500000"), 20L, 50_000L, 4);

        limits().update(keyId, configured);

        SessionLimits stored = limits().limitsFor(keyId);
        assertThat(stored.maxSpendUsd()).isEqualByComparingTo("2.5");
        assertThat(stored.maxTurns()).isEqualTo(20L);
        assertThat(stored.maxTokens()).isEqualTo(50_000L);
        assertThat(stored.toolLoopThreshold()).isEqualTo(4);
    }

    @Test
    void updatingReplacesEveryCap() {
        String keyId = existingKeyId();
        limits().update(keyId, new SessionLimits(new BigDecimal("1"), 5L, 5L, 5));

        limits().update(keyId, new SessionLimits(null, 9L, null, null));

        assertThat(limits().limitsFor(keyId)).isEqualTo(new SessionLimits(null, 9L, null, null));
    }

    @Test
    void limitsAreScopedToTheirKey() {
        String keyId = existingKeyId();
        limits().update(keyId, new SessionLimits(null, 1L, null, null));

        assertThat(limits().limitsFor(existingKeyId())).isEqualTo(SessionLimits.NONE);
    }
}
