package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.starter.AetherRouter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Attempt;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.cassette.CassetteSession;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The starter's router in a test: the routes and settings of the
 * application, on a test gateway made for each test.
 */
final class GatewaySlice implements TestSlice {

    private final CurrentTest<AetherTestGateway> current = new CurrentTest<>("The application called Aether's router");
    private final RoutingBeans routingBeans;
    private final Supplier<ApplicationRouting> routing;
    private volatile boolean recording;

    GatewaySlice(ConfigurableApplicationContext context) {
        Supplier<TestRouting> file = Once.of(() -> TestRouting.of(context, this::realProviderWhileRecording));
        this.routingBeans = new RoutingBeans(file);
        this.routing = Once.of(() -> ApplicationRouting.of(context, file.get()));
    }

    AetherRouter router() {
        CurrentGateway gateway = new CurrentGateway(current);
        return AetherRouter.of(gateway, gateway, gateway, () -> current.running().ifPresent(AetherTestGateway::forgetFailures));
    }

    RoutingBeans routingBeans() {
        return routingBeans;
    }

    @Override
    public boolean alwaysOnCassettes() {
        return false;
    }

    @Override
    public Running begin(Optional<Function<List<String>, CassetteSession>> cassette) {
        ApplicationRouting application = routing.get();
        Optional<CassetteSession> session = cassette.map(opener -> opener.apply(application.secrets()));
        Function<String, ProviderAdapter> provider = session.<Function<String, ProviderAdapter>>map(open -> open.recording()
                        ? name -> open.provider(routingBeans.realProvider(name).orElseThrow())
                        : open::provider)
                .orElse(MockLlm::named);
        AetherTestGateway gateway = application.gateway(provider);
        current.begin(gateway);
        recording = session.filter(CassetteSession::recording).isPresent();
        return new RunningTest(gateway, session);
    }

    private Optional<ProviderAdapter> realProviderWhileRecording(String name) {
        return recording ? routingBeans.realProvider(name) : Optional.empty();
    }

    private final class RunningTest implements Running {

        private final AetherTestGateway gateway;
        private final Optional<CassetteSession> session;

        private RunningTest(AetherTestGateway gateway, Optional<CassetteSession> session) {
            this.gateway = gateway;
            this.session = session;
        }

        @Override
        public Optional<AetherTestGateway> gateway() {
            return Optional.of(gateway);
        }

        @Override
        public Optional<CassetteSession> cassette() {
            return session;
        }

        @Override
        public Optional<AssertionError> swallowed() {
            return gateway.unmatchedRequestFailure()
                    .or(() -> session.filter(CassetteSession::recording).flatMap(recording -> calledWithoutAKey()));
        }

        private Optional<AssertionError> calledWithoutAKey() {
            return gateway.calls().stream()
                    .flatMap(call -> call.attempts().stream())
                    .filter(attempt -> attempt.errorType().filter(UpstreamFailure.CREDENTIALS_MISSING::equals).isPresent())
                    .map(Attempt::provider)
                    .findFirst()
                    .map(provider -> new AssertionError("The cassette was not written: provider \"" + provider + "\" has no credentials on this machine, "
                            + "and a recording of that would replay a failure. Set the key its entry in the routing file names, and record again."));
        }

        @Override
        public void end() {
            recording = false;
            current.end(gateway);
            gateway.close();
        }
    }

    private record CurrentGateway(CurrentTest<AetherTestGateway> test) implements ChatCompletionUseCase, ChatStreamUseCase, EmbeddingUseCase {

        @Override
        public ProviderResponse complete(ChatCompletionRequest request) {
            return test.get().complete(request);
        }

        @Override
        public ProviderResponse complete(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
            return test.get().complete(request, attempts);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request) {
            return test.get().stream(request);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
            return test.get().stream(request, attempts);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return test.get().embed(request);
        }
    }
}
