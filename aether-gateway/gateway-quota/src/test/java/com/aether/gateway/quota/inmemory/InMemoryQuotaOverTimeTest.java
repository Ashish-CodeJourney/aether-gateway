package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.QuotaOverTimeContract;

import java.time.Duration;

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
}
