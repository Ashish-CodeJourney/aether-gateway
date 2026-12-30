package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.QuotaOverTimeContract;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class InMemoryQuotaOverTimeTest extends QuotaOverTimeContract {

    private final MutableClock clock = new MutableClock(START);
    private final InMemoryQuotaAdapter adapter = new InMemoryQuotaAdapter(clock);

    @Override
    protected QuotaPort quota() {
        return adapter;
    }

    @Override
    protected void pass(Duration time) {
        clock.advance(time);
    }

    @Test
    void aRequestCostsNoMoreWithTenThousandInFlightOnAKeyWithoutLimits() {
        assertCheapWithTenThousandInFlight(new ApiKeyContext(keyId, null, null, null));
    }

    @Test
    void norOnAKeyWithABudget() {
        assertCheapWithTenThousandInFlight(new ApiKeyContext(keyId, null, null, 1_000_000_000L));
    }

    @Test
    void norOnAKeyWithAConcurrencyLimit() {
        assertCheapWithTenThousandInFlight(new ApiKeyContext(keyId, null, 1_000_000, null));
    }

    /** Takes some tens of milliseconds, and more than half a minute where each call looks at every request in flight. */
    private void assertCheapWithTenThousandInFlight(ApiKeyContext key) {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            IntStream.range(0, 10_000).forEach(i -> adapter.checkAndReserve(key, "running-" + i, 1));
            IntStream.range(0, 10_000).forEach(i -> {
                adapter.checkAndReserve(key, "r" + i, 1);
                adapter.renewConcurrencySlot(key.keyId(), "r" + i);
                adapter.reconcile(key.keyId(), "r" + i, 1);
                adapter.releaseConcurrencySlot(key.keyId(), "r" + i);
            });
        });
    }
}
