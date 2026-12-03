package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.port.ProviderAttemptObserver;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

final class RecordingAttemptObserver implements ProviderAttemptObserver {

    private final List<String> events = new CopyOnWriteArrayList<>();

    @Override
    public InFlightAttempt started(ProviderAttempt attempt) {
        String label = attempt.provider() + "#" + attempt.number();
        events.add("start " + label);
        return outcome -> events.add("end " + label + " " + outcome.outcome() + outcome.errorType().map(e -> " " + e).orElse(""));
    }

    List<String> events() {
        return List.copyOf(events);
    }
}
