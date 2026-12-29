package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.NoteOnTheThread;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/** Whichever thread an attempt runs on, its provider is called in the context of the request it is made for. */
class CallerContextRoutingTest {

    private enum Does { SERVES, FAILS, STAYS_SILENT }

    private final List<String> seen = new CopyOnWriteArrayList<>();

    @BeforeEach
    void write() {
        NoteOnTheThread.write("request-1");
    }

    @AfterEach
    void erase() {
        NoteOnTheThread.erase();
    }

    private final class Provider implements ProviderAdapter {
        private final String name;
        private final Deque<Does> script;

        private Provider(String name, Does... script) {
            this.name = name;
            this.script = new ArrayDeque<>(List.of(script));
        }

        private void note(String what) {
            seen.add(name + " " + what + " " + NoteOnTheThread.current());
        }

        private UpstreamFailure down() {
            return UpstreamFailure.from(new ProviderStreamException(503, "service_unavailable", "down", true));
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            note("invoke");
            return new ProviderResponse.ProviderError("provider_error", "bad", 400, false);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            note("embed");
            return EmbeddingOutcome.unsupportedBy(name);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            note("asked for a stream");
            Flux<ProviderResponse.StreamChunk> chunks = switch (script.poll()) {
                case SERVES -> Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true));
                case FAILS -> Flux.error(down().asStreamException());
                case STAYS_SILENT -> Flux.never();
            };
            return JdkFlowAdapter.publisherToFlowPublisher(chunks.doFirst(() -> note("subscribed to")));
        }
    }

    private static RoutingSource routing(Provider... providers) {
        RouteConfig route = new RouteConfig("alias", java.util.Arrays.stream(providers).map(p -> new ChainMember(p.name, "m", null)).toList());
        return new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return java.util.Arrays.stream(providers).filter(p -> p.name.equals(providerName)).<ProviderAdapter>map(p -> p).findFirst();
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("alias", route);
            }
        };
    }

    private static ResilientRouter chat(Provider... providers) {
        return new ResilientRouter(routing(providers), CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(1, 2), 1, UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(UpstreamLimit.FIRST_CHUNK, Duration.ofMillis(200)))),
                null);
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), stream);
    }

    private static void drain(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        JdkFlowAdapter.flowPublisherToFlux(stream).blockLast(Duration.ofSeconds(20));
    }

    @Test
    void aCallThatIsNotStreamed() {
        chat(new Provider("primary")).complete(request(false));

        assertThat(seen).containsExactly("primary invoke request-1");
    }

    @Test
    void anEmbedding() {
        new ResilientEmbeddingRouter(routing(new Provider("primary")), CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(1, 2), 1, UpstreamTimeouts.DEFAULTS, null).embed(new EmbeddingRequest("alias", List.of("hi"), null));

        assertThat(seen).containsExactly("primary embed request-1");
    }

    @Test
    void aStreamsSecondTryAfterAWaitAndItsFailoverAreMadeOnOtherThreads() {
        drain(chat(new Provider("primary", Does.FAILS, Does.FAILS), new Provider("fallback", Does.SERVES)).stream(request(true)));

        assertThat(seen).containsExactly(
                "primary asked for a stream request-1", "primary subscribed to request-1",
                "primary asked for a stream request-1", "primary subscribed to request-1",
                "fallback asked for a stream request-1", "fallback subscribed to request-1");
    }

    @Test
    void aStreamsFailoverFromASilentProviderIsMadeOnTheThreadOfItsLimit() {
        drain(chat(new Provider("primary", Does.STAYS_SILENT), new Provider("fallback", Does.SERVES)).stream(request(true)));

        assertThat(seen).containsExactly(
                "primary asked for a stream request-1", "primary subscribed to request-1",
                "fallback asked for a stream request-1", "fallback subscribed to request-1");
    }

    @Test
    void theContextIsThatOfTheSubscriberNotOfWhoeverAskedForTheStream() {
        Flow.Publisher<ProviderResponse.StreamChunk> stream = chat(new Provider("primary", Does.SERVES)).stream(request(true));
        NoteOnTheThread.write("request-2");

        drain(stream);

        assertThat(seen).containsExactly("primary asked for a stream request-2", "primary subscribed to request-2");
    }
}
