package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.CustomerSpendPort;
import com.aether.gateway.quota.CustomerSpendOverTimeContract;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

class InMemoryCustomerSpendOverTimeTest extends CustomerSpendOverTimeContract {

    private final MutableClock now = new MutableClock(START);
    private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend(new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.instant();
        }
    }, LEASE);

    @Override
    protected CustomerSpendPort spend() {
        return spend;
    }

    @Override
    protected void pass(Duration time) {
        now.advance(time);
    }
}
