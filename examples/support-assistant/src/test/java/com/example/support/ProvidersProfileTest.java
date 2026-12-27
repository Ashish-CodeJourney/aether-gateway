package com.example.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The real-provider profile cannot be exercised without keys, but it can be
 * loaded: an unknown provider type, a bad base URL or a route to a provider
 * that is not declared all fail at startup. No provider is called.
 */
class ProvidersProfileTest {

    @ParameterizedTest
    @ValueSource(strings = {"anthropic-first", "ollama-first", "openai-compatible-first"})
    void startsWithEachChainTheReadmeOffers(String route) {
        // The starter resolves every provider host at startup, so this needs DNS.
        assumeTrue(Stream.of("api.anthropic.com", "api.openai.com").allMatch(ProvidersProfileTest::resolves), "provider hosts do not resolve");

        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SupportApplication.class)
                .profiles("providers")
                .properties("server.port=0", "SUPPORT_ROUTE=" + route)
                .run()) {
            assertThat(context.getBean(SupportProperties.class).model()).isEqualTo(route);
        }
    }

    private static boolean resolves(String host) {
        try {
            InetAddress.getByName(host);
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
