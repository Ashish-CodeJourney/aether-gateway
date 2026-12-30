package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.starter.AetherRouter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.adapter.JdkFlowAdapter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Under the slice no provider is reached, whichever way the application takes; a recording run reaches them and keeps no refused key. */
@RunsFixtures
class NoProviderIsCalledTest {

    private static final String KEY = "zebra-crossing-0123456789";
    private static final MockWebServer PROVIDER = refusesEveryKey();

    @TempDir
    Path cassettes;

    private static MockWebServer refusesEveryKey() {
        MockWebServer server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String key = Stream.of("x-api-key", "x-goog-api-key", "Authorization").map(request::getHeader).filter(Objects::nonNull)
                        .findFirst().orElse(KEY).replace("Bearer ", "");
                boolean broken = request.getBody().readUtf8().contains("break");
                return new MockResponse().setResponseCode(broken ? 500 : 401).setHeader("Content-Type", "application/json")
                        .setBody("{\"error\":{\"message\":\"Incorrect key " + key + ", partial " + key.substring(0, 12) + "****"
                                + key.substring(key.length() - 6) + "\"}}");
            }
        });
        try {
            server.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return server;
    }

    private EngineExecutionResults run(String mode, Class<?> fixture) {
        return Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture);
    }

    private List<Path> files() throws IOException {
        try (Stream<Path> files = Files.walk(cassettes)) {
            return files.filter(Files::isRegularFile).toList();
        }
    }

    private static ChatCompletionRequest ask(String alias, String question, boolean stream) {
        return new ChatCompletionRequest(alias, List.of(new ChatMessage("user", question)), stream);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TheKeyIsSet {
        @Bean
        ProviderAdapterContext environmentWithTheKey() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of("RECORDING_TEST_LLM", KEY));
        }
    }

    @Fixture
    @SpringBootTest(classes = {SupportApplication.class, TheKeyIsSet.class}, properties = {
            "aether.routing.location=classpath:routing-families.yaml", "aether.security.allowed-provider-hosts=localhost"})
    @AetherSpringTest
    abstract static class OnTheSlice {
        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", () -> "http://localhost:" + PROVIDER.getPort());
        }
    }

    static class GoesPastTheRouter extends OnTheSlice {
        @Test
        void throughTheRoutingRepository(@Autowired RoutingPolicyRepository repository, @Autowired ConfigurableListableBeanFactory beans) {
            ProviderAdapter provider = repository.adapterFor("openai").orElseThrow();

            assertThat(provider.providerName()).isEqualTo("openai");
            assertThat(repository.allRoutes()).containsKey("openai");
            assertThat(repository.adapterFor("nobody")).isEmpty();
            assertThatThrownBy(() -> provider.invoke(ask("m", "hi", false))).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("No provider is called under @AetherSpringTest").hasMessageContaining("\"openai\"");
            assertThatThrownBy(() -> provider.invokeStreaming(ask("m", "hi", true))).hasMessageContaining("No provider is called");
            assertThatThrownBy(() -> provider.embed(new EmbeddingRequest("m", List.of("hi"), null))).hasMessageContaining("No provider is called");
            assertThatThrownBy(() -> provider.countInputTokens(ask("m", "hi", false))).hasMessageContaining("No provider is called");
            assertThatThrownBy(provider::batches).hasMessageContaining("No provider is called");
            repository.reload();
            assertThat(beans.containsSingleton("aetherRoutingPolicyRepository.aether-testkit-real")).isFalse();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OwnUseCase {
        @Bean
        ChatCompletionUseCase ownUseCase(RoutingPolicyRepository repository) {
            return request -> repository.adapterFor("openai").orElseThrow().invoke(request);
        }
    }

    @ContextConfiguration(classes = OwnUseCase.class)
    static class HasItsOwnUseCase extends OnTheSlice {
        @Test
        void asks(@Autowired ChatCompletionUseCase chat) {
            chat.complete(ask("openai", "hi", false));
        }
    }

    @Test
    void aProviderAskedPastTheRouterSaysThatNoneIsCalled() {
        int before = PROVIDER.getRequestCount();

        assertThat(failures(run("replay", GoesPastTheRouter.class))).isEmpty();
        assertThat(onlyFailure(run("replay", HasItsOwnUseCase.class))).hasMessageContaining("No provider is called under @AetherSpringTest");

        assertThat(PROVIDER.getRequestCount()).isEqualTo(before);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OwnPrimaryRouter {
        @Bean
        @Primary
        AetherRouter ownRouter(RoutingPolicyRepository repository) {
            return AetherRouter.of(request -> repository.adapterFor("openai").orElseThrow().invoke(request), request -> null, request -> null, () -> {
            });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OwnRouter {
        @Bean
        AetherRouter anotherRouter() {
            return AetherRouter.of(request -> null, request -> null, request -> null, () -> {
            });
        }
    }

    @ContextConfiguration(classes = OwnPrimaryRouter.class)
    static class HasAPrimaryRouter extends OnTheSlice {
        @Test
        void neverRuns(@Autowired ChatCompletionUseCase chat) {
            chat.complete(ask("openai", "hi", false));
        }
    }

    @ContextConfiguration(classes = OwnRouter.class)
    static class HasAnotherRouter extends OnTheSlice {
        @Test
        void neverRuns(@Autowired ChatCompletionUseCase chat) {
            chat.complete(ask("openai", "hi", false));
        }
    }

    @Test
    void aRouterOfTheApplicationsOwnStopsTheContextAndSaysWhatToDo() {
        int before = PROVIDER.getRequestCount();

        assertThat(onlyFailure(run("replay", HasAPrimaryRouter.class))).hasStackTraceContaining("The application defines its own AetherRouter (ownRouter)")
                .hasStackTraceContaining("ChatCompletionUseCase");
        assertThat(onlyFailure(run("replay", HasAnotherRouter.class))).hasStackTraceContaining("The application defines its own AetherRouter (anotherRouter)");

        assertThat(PROVIDER.getRequestCount()).isEqualTo(before);
    }

    @AetherCassette("refused")
    abstract static class MeetsARefusal extends OnTheSlice {

        abstract String alias();

        @Test
        void chat(@Autowired ChatCompletionUseCase chat) {
            assertThat(chat.complete(ask(alias(), "hi", false))).isInstanceOf(ProviderResponse.ProviderError.class);
        }

        @Test
        void stream(@Autowired ChatStreamUseCase streams) {
            assertThatThrownBy(() -> JdkFlowAdapter.flowPublisherToFlux(streams.stream(ask(alias(), "hi", true))).collectList().block(Duration.ofSeconds(20)))
                    .isNotNull();
        }
    }

    static class OpenAiRefuses extends MeetsARefusal {
        @Override
        String alias() {
            return "openai";
        }

        @Test
        void embedding(@Autowired EmbeddingUseCase embeddings) {
            embeddings.embed(new EmbeddingRequest(alias(), List.of("hi"), null, null));
        }
    }

    static class AnthropicRefuses extends MeetsARefusal {
        @Override
        String alias() {
            return "anthropic";
        }
    }

    static class GeminiRefuses extends MeetsARefusal {
        @Override
        String alias() {
            return "gemini";
        }
    }

    @Test
    void aRecordingInWhichTheKeyWasRefusedIsNotWritten() throws IOException {
        for (Class<?> family : List.of(OpenAiRefuses.class, AnthropicRefuses.class, GeminiRefuses.class)) {
            assertThat(failures(run("record", family))).hasSizeGreaterThanOrEqualTo(2)
                    .allSatisfy(failure -> assertThat(failure).hasMessageContaining("was not written").hasMessageContaining("refused the key"));
        }
        assertThat(files()).isEmpty();
    }

    @AetherCassette("broken")
    static class MeetsABrokenProvider extends OnTheSlice {
        @Test
        void everyFamily(@Autowired ChatCompletionUseCase chat, @Autowired ChatStreamUseCase streams, AetherTestGateway gateway) {
            for (String alias : List.of("openai", "anthropic", "gemini")) {
                assertThat(chat.complete(ask(alias, "break", false))).isInstanceOf(ProviderResponse.ProviderError.class);
                assertThatThrownBy(() -> JdkFlowAdapter.flowPublisherToFlux(streams.stream(ask(alias, "break", true))).collectList()
                        .block(Duration.ofSeconds(20))).isNotNull();
            }
        }
    }

    @Test
    void anErrorThatRepeatsPartOfTheKeyIsRecordedWithoutIt() throws IOException {
        assertThat(failures(run("record", MeetsABrokenProvider.class))).isEmpty();

        assertThat(files()).singleElement().satisfies(file -> assertThat(Files.readString(file))
                .contains("partial [SECRET_1]****[SECRET_1]").doesNotContain("zebra", "456789"));
        assertThat(failures(run("replay", MeetsABrokenProvider.class))).isEmpty();
    }
}
