package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.NoteOnTheThread;
import com.aether.gateway.router.resilience.ResilientRouter;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What has to happen before a provider can be called, the check of its
 * addresses and building an adapter that could not be built when the
 * routing file was loaded, may wait for a slow resolver. For a stream
 * that wait is part of the stream: it is made when the stream is
 * subscribed to, away from the subscriber's thread, and is held to the
 * limit of the first chunk.
 */
class StreamPreparationTest {

    /** The two waits, each made by the first call after the last answer has become too old. */
    private enum Waits { FOR_THE_ADDRESS_CHECK, FOR_THE_BUILD }

    private static final Duration FIRST_CHUNK = Duration.ofMillis(300);
    private static final Duration LONG_ENOUGH = Duration.ofSeconds(20);

    private static final String TWO_PROVIDERS = """
            providers:
              primary:
                type: openai
                baseUrl: https://models.example.test/v1
                apiKeyEnvVar: MODELS_KEY
              fallback:
                type: echo
            routes:
              - alias: smart
                chain:
                  - { provider: primary, model: m }
                  - { provider: fallback, model: m }
              - alias: only
                chain:
                  - { provider: primary, model: m }
            """;

    private static final class Upstream implements ProviderAdapter {
        private final String name;
        private final Set<RequestParameter> ignores;
        private final AtomicInteger calls = new AtomicInteger();
        private final List<String> notes = new CopyOnWriteArrayList<>();

        private Upstream(String name, Set<RequestParameter> ignores) {
            this.name = name;
            this.ignores = ignores;
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 1L, "m",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", name), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new ProviderResponse.StreamChunk("s", 0, name, true))
                    .doFirst(() -> notes.add(String.valueOf(NoteOnTheThread.current()))));
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return request.options().seed() == null ? Set.of() : ignores;
        }

        @Override
        public boolean usesKeyOfCaller(String apiKeyId) {
            return "brings-a-key".equals(apiKeyId);
        }
    }

    /** Routing on which the primary's next call finds that it has to wait, until the test lets it go on. */
    private final class Fixture {
        private final Upstream primary;
        private final Upstream fallback = new Upstream("fallback", Set.of());
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2027-01-01T00:00:00Z"));
        private final AtomicInteger waits = new AtomicInteger();
        private final CountDownLatch waiting = new CountDownLatch(1);
        private final CountDownLatch goOn = new CountDownLatch(1);
        private final AtomicReference<Boolean> loaded = new AtomicReference<>(false);
        private final BulkheadRegistry bulkheads = BulkheadRegistry.ofDefaults();
        private final RoutingPolicyRepository routing;

        private Fixture(Waits waits, Set<RequestParameter> ignoredByThePrimary) throws IOException {
            this.primary = new Upstream("primary", ignoredByThePrimary);
            this.routing = new RoutingPolicyRepository(Files.writeString(tempDir.resolve("routing.yaml"), TWO_PROVIDERS),
                    cfg -> {
                        if (cfg.name().equals("fallback")) {
                            return fallback;
                        }
                        if (waits == Waits.FOR_THE_BUILD) {
                            if (!loaded.get()) {
                                throw new UnresolvableProviderHostException("token host could not be resolved", new UnknownHostException("login"));
                            }
                            waitToGoOn();
                        }
                        return primary;
                    },
                    RoutingLoadOptions.defaults().reportingWarningsTo(warning -> { }).tellingTimeWith(now::get).resolvingHostsWith(host -> {
                        if (waits == Waits.FOR_THE_ADDRESS_CHECK && loaded.get()) {
                            waitToGoOn();
                        }
                        return new InetAddress[] {InetAddress.getByName("93.184.216.34")};
                    }));
            loaded.set(true);
            now.updateAndGet(instant -> instant.plus(Duration.ofSeconds(31)));
        }

        /** As a resolver does, this takes no notice of an interrupt until it has its answer. */
        private void waitToGoOn() {
            waits.incrementAndGet();
            waiting.countDown();
            boolean interrupted = false;
            while (true) {
                try {
                    goOn.await(60, TimeUnit.SECONDS);
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private ProviderAdapter adapter() {
            return routing.adapterFor("primary").orElseThrow();
        }

        private ResilientRouter router(int retries) {
            return new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), bulkheads, new RetryBackoff(1, 2), retries,
                    UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(
                            UpstreamLimit.FIRST_CHUNK, FIRST_CHUNK, UpstreamLimit.RESPONSE, FIRST_CHUNK))), null);
        }
    }

    @TempDir
    Path tempDir;

    @AfterEach
    void erase() {
        NoteOnTheThread.erase();
    }

    private static ChatCompletionRequest chat(String alias, boolean stream) {
        return new ChatCompletionRequest(alias, List.of(new ChatMessage("user", "hi")), stream);
    }

    private static ChatCompletionRequest withASeed(String alias, boolean stream, boolean strict) {
        return chat(alias, stream).withOptions(GenerationOptions.NONE.withSeed(7L).withStrict(strict));
    }

    private record Read(List<String> contents, Throwable error, StreamAttribution attribution) {
    }

    private static Read read(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        AtomicReference<Throwable> error = new AtomicReference<>();
        List<String> contents = JdkFlowAdapter.flowPublisherToFlux(stream).map(ProviderResponse.StreamChunk::deltaContent)
                .onErrorResume(failure -> {
                    error.set(failure);
                    return Flux.empty();
                }).collectList().block(LONG_ENOUGH);
        return new Read(contents, error.get(), AttributedStream.attributionOf(stream).orElse(null));
    }

    @ParameterizedTest
    @EnumSource(Waits.class)
    void neitherAskingForAStreamNorSubscribingToItWaits(Waits waits) throws Exception {
        Fixture fixture = new Fixture(waits, Set.of());
        List<String> contents = new CopyOnWriteArrayList<>();
        CountDownLatch ended = new CountDownLatch(1);
        NoteOnTheThread.write("request-1");

        Flow.Publisher<ProviderResponse.StreamChunk> stream = fixture.adapter().invokeStreaming(chat("m", true));
        assertThat(fixture.waits).as("nothing is done for a stream nobody has subscribed to").hasValue(0);
        JdkFlowAdapter.flowPublisherToFlux(stream).doFinally(end -> ended.countDown())
                .subscribe(chunk -> contents.add(chunk.deltaContent()));

        assertThat(fixture.waiting.await(20, TimeUnit.SECONDS)).isTrue();
        assertThat(contents).isEmpty();
        fixture.goOn.countDown();
        assertThat(ended.await(20, TimeUnit.SECONDS)).isTrue();
        assertThat(contents).containsExactly("primary");
        assertThat(fixture.primary.notes).as("the call is still made in the caller's context").containsExactly("request-1");
    }

    @ParameterizedTest
    @EnumSource(Waits.class)
    void aWaitLongerThanTheFirstChunkLimitIsCutAndTheStreamFailsOverAsACallThatIsNotStreamedDoes(Waits waits) throws Exception {
        List<List<String>> reported = new CopyOnWriteArrayList<>();
        for (boolean streamed : List.of(true, false)) {
            List<String> events = new CopyOnWriteArrayList<>();
            ProviderAttemptObserver observer = attempt -> {
                events.add("start " + attempt.provider());
                return outcome -> events.add("end " + attempt.provider() + " " + outcome.outcome() + " " + outcome.errorType().orElse(""));
            };
            Fixture fixture = new Fixture(waits, Set.of());
            try {
                List<String> chain;
                int upstreamAttempts;
                if (streamed) {
                    Read read = read(fixture.router(1).stream(chat("smart", true), observer));
                    assertThat(read.contents()).containsExactly("fallback");
                    chain = read.attribution().failoverChain();
                    upstreamAttempts = read.attribution().upstreamAttempts();
                } else {
                    var served = (ProviderResponse.Completion) fixture.router(1).complete(chat("smart", false), observer);
                    chain = served.failoverChain();
                    upstreamAttempts = served.upstreamAttempts();
                }
                assertThat(chain).as("streamed: %s", streamed).containsExactly("primary", "fallback");
                assertThat(upstreamAttempts).as("streamed: %s", streamed).isEqualTo(2);
                assertThat(fixture.primary.calls).hasValue(0);
                assertThat(fixture.waits).hasValue(1);
                reported.add(events);
            } finally {
                fixture.goOn.countDown();
            }
        }
        assertThat(reported.get(0)).as("an observer is told the same of both").isEqualTo(reported.get(1)).hasSize(4);
    }

    @ParameterizedTest
    @EnumSource(Waits.class)
    void aStreamCancelledDuringTheWaitNeverCallsTheProviderAndWhatWasFoundOutIsKept(Waits waits) throws Exception {
        Fixture fixture = new Fixture(waits, Set.of());
        Disposable reader = JdkFlowAdapter.flowPublisherToFlux(fixture.router(1).stream(chat("smart", true))).subscribe();
        assertThat(fixture.waiting.await(20, TimeUnit.SECONDS)).isTrue();

        reader.dispose();

        assertThat(fixture.bulkheads.bulkhead("primary").getMetrics().getAvailableConcurrentCalls()).isEqualTo(25);
        fixture.goOn.countDown();
        long deadline = System.nanoTime() + LONG_ENOUGH.toNanos();
        while (!read(fixture.adapter().invokeStreaming(chat("m", true))).contents().equals(List.of("primary"))) {
            assertThat(System.nanoTime()).as("the provider can be called once the wait is over").isLessThan(deadline);
            Thread.sleep(10);
        }
        assertThat(fixture.waits).as("nobody had to wait for it again").hasValue(1);
        assertThat(fixture.primary.calls).as("only the call after the cancelled one").hasValue(1);
        assertThat(fixture.fallback.calls).hasValue(0);
    }

    // ---- questions about a provider that is not built yet ----

    @Test
    void askingWhatAProviderIgnoresOrWhoseKeyItUsesNeverBuildsIt() throws IOException {
        Fixture fixture = new Fixture(Waits.FOR_THE_BUILD, Set.of(RequestParameter.SEED));

        assertThat(fixture.adapter().ignoredParameters(withASeed("m", false, false))).isEmpty();
        assertThat(fixture.adapter().usesKeyOfCaller("key")).as("it is not known, so it may").isTrue();

        assertThat(fixture.waits).hasValue(0);
    }

    @ParameterizedTest
    @EnumSource(StreamedOrNot.class)
    void aParameterThatIsIgnoredIsReportedAlsoWhenTheProviderIsBuiltByTheRequestItself(StreamedOrNot call) throws IOException {
        Fixture fixture = new Fixture(Waits.FOR_THE_BUILD, Set.of(RequestParameter.SEED));
        fixture.goOn.countDown();

        assertThat(call.ignoredParameters(fixture.router(1), withASeed("only", call == StreamedOrNot.STREAMED, false)))
                .containsExactly(RequestParameter.SEED);
        assertThat(fixture.primary.calls).hasValue(1);
    }

    @ParameterizedTest
    @EnumSource(StreamedOrNot.class)
    void aStrictRequestNeverReachesAProviderThatWouldIgnoreItsParameterAlsoWhenItBuildsThatProvider(StreamedOrNot call) throws IOException {
        Fixture fixture = new Fixture(Waits.FOR_THE_BUILD, Set.of(RequestParameter.SEED));
        fixture.goOn.countDown();

        assertThat(call.servedBy(fixture.router(1), withASeed("smart", call == StreamedOrNot.STREAMED, true))).isEqualTo("fallback");
        assertThat(fixture.primary.calls).hasValue(0);
    }

    /** The observer is told of the try after the router asked what the provider ignores and before it calls it. */
    @ParameterizedTest
    @EnumSource(StreamedOrNot.class)
    void aParameterIsReportedAndAStrictRequestRefusedAlsoWhenAnotherRequestBuildsTheProviderInBetween(StreamedOrNot call) throws IOException {
        for (boolean strict : List.of(false, true)) {
            Fixture fixture = new Fixture(Waits.FOR_THE_BUILD, Set.of(RequestParameter.SEED));
            fixture.goOn.countDown();
            ProviderAttemptObserver buildsInBetween = attempt -> {
                fixture.adapter().countInputTokens(chat("m", false));
                return outcome -> { };
            };
            ChatCompletionRequest request = withASeed(strict ? "smart" : "only", call == StreamedOrNot.STREAMED, strict);

            Served served = call.served(fixture.router(0), request, buildsInBetween);

            assertThat(fixture.waits).as("built in between, once").hasValue(1);
            assertThat(served.by()).isEqualTo(strict ? "fallback" : "primary");
            assertThat(served.ignored()).isEqualTo(strict ? Set.of() : Set.of(RequestParameter.SEED));
            assertThat(served.upstreamAttempts()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @EnumSource(StreamedOrNot.class)
    void anObserverIsToldOfAProviderThatWasPassedOverForAParameterThatNothingWasSentToIt(StreamedOrNot call) throws IOException {
        Fixture fixture = new Fixture(Waits.FOR_THE_BUILD, Set.of(RequestParameter.SEED));
        fixture.goOn.countDown();
        List<AttemptOutcome> outcomes = new CopyOnWriteArrayList<>();

        call.served(fixture.router(1), withASeed("smart", call == StreamedOrNot.STREAMED, true), attempt -> outcomes::add);

        assertThat(outcomes).containsExactly(AttemptOutcome.failedOver(AttemptOutcome.WOULD_IGNORE_PARAMETER), AttemptOutcome.served());
        assertThat(outcomes.getFirst().reachedAProvider()).isFalse();
    }

    @Test
    void aBuildThatFailedBecauseItsCallWasGivenUpOnSaysNothingAboutTheProvider() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        AtomicInteger builds = new AtomicInteger();
        List<String> warnings = new CopyOnWriteArrayList<>();
        Upstream upstream = new Upstream("p", Set.of());
        ProviderAdapter deferred = new DeferredProviderAdapter("p", () -> {
            if (builds.incrementAndGet() == 1) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("closed by the interrupt");
            }
            return upstream;
        }, now::get, warnings::add, "not resolved");
        now.set(Instant.EPOCH.plus(Duration.ofMinutes(1)));

        ProviderResponse first = deferred.invoke(chat("m", false));
        assertThat(Thread.interrupted()).isTrue();
        ProviderResponse second = deferred.invoke(chat("m", false));

        assertThat(first).isInstanceOf(ProviderResponse.ProviderError.class);
        assertThat(second).as("the next call builds it at once").isInstanceOf(ProviderResponse.Completion.class);
        assertThat(warnings).isEmpty();
    }

    private record Served(String by, Set<RequestParameter> ignored, int upstreamAttempts) {
    }

    private enum StreamedOrNot {
        STREAMED {
            @Override
            Served served(ResilientRouter router, ChatCompletionRequest request, ProviderAttemptObserver observer) {
                StreamAttribution attribution = read(router.stream(request, observer)).attribution();
                return new Served(attribution.servedByProvider(), attribution.ignoredParameters(), attribution.upstreamAttempts());
            }
        },
        NOT_STREAMED {
            @Override
            Served served(ResilientRouter router, ChatCompletionRequest request, ProviderAttemptObserver observer) {
                var served = (ProviderResponse.Completion) router.complete(request, observer);
                return new Served(served.servedByProvider(), served.ignoredParameters(), served.upstreamAttempts());
            }
        };

        abstract Served served(ResilientRouter router, ChatCompletionRequest request, ProviderAttemptObserver observer);

        Set<RequestParameter> ignoredParameters(ResilientRouter router, ChatCompletionRequest request) {
            return served(router, request, ProviderAttemptObserver.NOOP).ignored();
        }

        String servedBy(ResilientRouter router, ChatCompletionRequest request) {
            return served(router, request, ProviderAttemptObserver.NOOP).by();
        }
    }
}
