package com.aether.gateway.router.routing;

import com.aether.gateway.core.port.ProviderAdapter;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/** For tests in other packages: a provider that could not be built at load and that its first call builds. */
public final class BuiltLate {

    private BuiltLate() {
    }

    public static ProviderAdapter byItsFirstCall(ProviderAdapter provider) {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        ProviderAdapter late = new DeferredProviderAdapter(provider.providerName(), () -> provider, now::get, warning -> { }, "not resolved");
        now.set(Instant.EPOCH.plus(Duration.ofHours(1)));
        return late;
    }
}
