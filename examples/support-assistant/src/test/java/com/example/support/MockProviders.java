package com.example.support;

import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.testkit.MockLlm;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Puts a scripted {@link MockLlm} behind every provider in routing.yaml.
 * The starter asks application factories before its own, so the routes,
 * the chain order and the starter's router stay exactly as in production
 * and only the provider calls are replaced.
 *
 * <p>The mocks and the starter's circuit breakers live as long as the
 * Spring context. A test class using this resets the mocks after each test
 * and sets {@code aether.routing.circuit-breaker.minimum-calls} higher than
 * its tests will reach; otherwise failures scripted in one test open a
 * breaker for the next.
 */
@TestConfiguration(proxyBeanMethods = false)
class MockProviders {

    private final Map<String, MockLlm> mocks = new ConcurrentHashMap<>();

    @Bean
    ProviderAdapterFactory scriptedProviders() {
        return (provider, context) -> Optional.of(named(provider.name()));
    }

    MockLlm named(String provider) {
        return mocks.computeIfAbsent(provider, MockLlm::named);
    }

    void reset() {
        mocks.values().forEach(MockLlm::reset);
    }
}
