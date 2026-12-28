package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A test gateway given an application's own limits judges calls by them, as the application's router would. */
class GatewayWithApplicationSettingsTest {

    private static final UpstreamTimeouts TWO_SECONDS_TO_ANSWER = UpstreamTimeouts.DEFAULTS.with(
            new TimeoutOverrides(Map.of(UpstreamLimit.RESPONSE, Duration.ofSeconds(2))));

    private static MockLlm answeringAfter(String provider, Duration latency) {
        return MockLlm.named(provider).alwaysReplies(Reply.text("from " + provider).after(latency));
    }

    @Test
    void anAttemptIsCutAtTheGlobalLimitGiven() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(answeringAfter("slow", Duration.ofSeconds(3)), answeringAfter("quick", Duration.ZERO))
                .upstreamTimeouts(TWO_SECONDS_TO_ANSWER)
                .build();

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("from quick");
        assertThat(gateway.lastCall().attempts().getFirst().errorType()).contains("provider_timeout");
    }

    @Test
    void aProvidersOwnLimitReplacesTheGlobalOne() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(answeringAfter("slow", Duration.ofSeconds(3)), answeringAfter("quick", Duration.ZERO))
                .upstreamTimeouts(TWO_SECONDS_TO_ANSWER)
                .providerTimeouts("slow", new TimeoutOverrides(Map.of(UpstreamLimit.RESPONSE, Duration.ofSeconds(10))))
                .build();

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("from slow");
    }

    @Test
    void limitsForAProviderTheGatewayDoesNotHaveAreRefused() {
        assertThatThrownBy(() -> AetherTestGateway.builder()
                .provider(MockLlm.named("primary"))
                .providerTimeouts("primry", TimeoutOverrides.NONE)
                .build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Timeouts are set for provider \"primry\", which this gateway does not have. Providers: [primary]");
    }

    @Test
    void aProviderServesNoMoreCallsAtOnceThanAllowed() throws Exception {
        CountDownLatch called = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MockLlm busy = MockLlm.named("busy");
        busy.when(request -> {
            called.countDown();
            try {
                return release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }).thenReply("from busy");
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(busy, answeringAfter("spare", Duration.ZERO))
                .route(new RouteConfig("chat", List.of(new ChainMember("busy", "m", null), new ChainMember("spare", "m", null))))
                .maxConcurrentCalls(1)
                .build();

        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            Future<String> first = other.submit(() -> gateway.chat("chat", "one").text());
            called.await(20, TimeUnit.SECONDS);

            assertThat(gateway.chat("chat", "two").text()).isEqualTo("from spare");
            release.countDown();
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo("from busy");
        }
    }

    @Test
    void atLeastOneCallMustBeAllowed() {
        assertThatThrownBy(() -> AetherTestGateway.builder().maxConcurrentCalls(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("maxConcurrentCalls must be at least 1, got 0");
    }
}
