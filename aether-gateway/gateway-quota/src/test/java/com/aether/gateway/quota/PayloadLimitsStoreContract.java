package com.aether.gateway.quota;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class PayloadLimitsStoreContract {

    protected abstract PayloadLimitsStorePort store();

    protected abstract String existingKeyId();

    @Test
    void aKeyWithNoStoredLimitsHasNone() {
        assertThat(store().find(existingKeyId())).isEmpty();
    }

    @Test
    void storedLimitsAreReturnedForThatKey() {
        String keyId = existingKeyId();
        var limits = new PayloadLimits(65_536, 60, PayloadLimits.OverLimitAction.TRIM, 3, 5_000_000_000L);

        store().save(keyId, limits);

        assertThat(store().find(keyId)).contains(limits);
    }

    @Test
    void savingAgainReplacesEveryLimit() {
        String keyId = existingKeyId();
        store().save(keyId, new PayloadLimits(1, 2, PayloadLimits.OverLimitAction.TRIM, 3, 4L));

        store().save(keyId, new PayloadLimits(null, 9, PayloadLimits.OverLimitAction.REJECT, 0));

        assertThat(store().find(keyId)).contains(new PayloadLimits(null, 9, PayloadLimits.OverLimitAction.REJECT, 0));
    }

    @Test
    void limitsAreScopedToTheirKey() {
        store().save(existingKeyId(), new PayloadLimits(1, null, PayloadLimits.OverLimitAction.REJECT, 0));

        assertThat(store().find(existingKeyId())).isEmpty();
    }
}
