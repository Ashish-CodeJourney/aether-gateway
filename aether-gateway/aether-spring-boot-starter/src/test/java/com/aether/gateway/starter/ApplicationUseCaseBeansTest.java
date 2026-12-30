package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application bean of a use-case type replaces the starter's, with no
 * {@code @Primary}: all three at once when one object implements them
 * all, or one at a time with the others still served by the starter's
 * router.
 */
class ApplicationUseCaseBeansTest {

    private static final String NO_ROUTING_FILE = "aether.routing.location=classpath:no-such-routing.yaml";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
            .withBean(Assistant.class);

    record Assistant(ChatCompletionUseCase chat, ChatStreamUseCase chatStream, EmbeddingUseCase embeddings) {
    }

    @Configuration(proxyBeanMethods = false)
    static class TestGatewayInPlaceOfTheRouter {

        @Bean
        AetherTestGateway gateway() {
            MockLlm primary = MockLlm.named("primary").alwaysReplies("scripted answer").embeds(3);
            return AetherTestGateway.builder().providers(primary).route("support", "primary").build();
        }
    }

    @Test
    void aTestGatewayBeanReplacesAllThreeUseCases() {
        runner.withUserConfiguration(TestGatewayInPlaceOfTheRouter.class).run(context -> {
            AetherTestGateway gateway = context.getBean(AetherTestGateway.class);
            Assistant assistant = context.getBean(Assistant.class);

            assertThat(context).hasNotFailed();
            assertThat(assistant.chat()).isSameAs(gateway);
            assertThat(assistant.chatStream()).isSameAs(gateway);
            assertThat(assistant.embeddings()).isSameAs(gateway);
            assertThat(context)
                    .hasSingleBean(ChatCompletionUseCase.class)
                    .hasSingleBean(ChatStreamUseCase.class)
                    .hasSingleBean(EmbeddingUseCase.class);
            assertThat(servedBy(assistant.chat().complete(chat("support")))).isEqualTo("primary");
        });
    }

    @Test
    void anApplicationThatReplacesAllThreeUseCasesNeedsNoRoutingFile() {
        runner.withUserConfiguration(TestGatewayInPlaceOfTheRouter.class)
                .withPropertyValues(NO_ROUTING_FILE)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void theRoutingFileIsStillRequiredWhenTheStarterServesAUseCase() {
        runner.withPropertyValues(NO_ROUTING_FILE).run(context -> assertThat(context).hasFailed());
        runner.withBean(ChatCompletionUseCase.class, () -> request -> answer("own"))
                .withPropertyValues(NO_ROUTING_FILE)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void anApplicationsChatCompletionUseCaseLeavesStreamingAndEmbeddingsOnTheStartersRouter() {
        ChatCompletionUseCase own = request -> answer("own");

        runner.withBean("ownChat", ChatCompletionUseCase.class, () -> own).run(context -> {
            Assistant assistant = context.getBean(Assistant.class);

            assertThat(context).hasNotFailed();
            assertThat(assistant.chat()).isSameAs(own);
            assertThat(context).hasSingleBean(ChatCompletionUseCase.class);
            assertThat(streamed(assistant.chatStream().stream(chat("echo")))).isNotEmpty();
            assertThat(assistant.embeddings().embed(embedding("echo"))).isNotNull();
        });
    }

    @Test
    void anApplicationsChatStreamUseCaseLeavesCompletionsAndEmbeddingsOnTheStartersRouter() {
        ChatStreamUseCase own = request -> subscriber -> {
        };

        runner.withBean("ownStream", ChatStreamUseCase.class, () -> own).run(context -> {
            Assistant assistant = context.getBean(Assistant.class);

            assertThat(context).hasNotFailed();
            assertThat(assistant.chatStream()).isSameAs(own);
            assertThat(context).hasSingleBean(ChatStreamUseCase.class);
            assertThat(servedBy(assistant.chat().complete(chat("echo")))).isEqualTo("echo");
            assertThat(assistant.embeddings().embed(embedding("echo"))).isNotNull();
        });
    }

    @Test
    void anApplicationsEmbeddingUseCaseLeavesChatOnTheStartersRouter() {
        EmbeddingUseCase own = request -> null;

        runner.withBean("ownEmbeddings", EmbeddingUseCase.class, () -> own).run(context -> {
            Assistant assistant = context.getBean(Assistant.class);

            assertThat(context).hasNotFailed();
            assertThat(assistant.embeddings()).isSameAs(own);
            assertThat(context).hasSingleBean(EmbeddingUseCase.class);
            assertThat(servedBy(assistant.chat().complete(chat("echo")))).isEqualTo("echo");
            assertThat(streamed(assistant.chatStream().stream(chat("echo")))).isNotEmpty();
        });
    }

    @Test
    void oneApplicationBeanImplementingBothChatUseCasesReplacesBothAndEmbeddingsStayOnTheStarter() {
        class OwnChat implements ChatCompletionUseCase, ChatStreamUseCase {
            @Override
            public ProviderResponse complete(ChatCompletionRequest request) {
                return answer("own");
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request) {
                return subscriber -> {
                };
            }
        }
        OwnChat own = new OwnChat();

        runner.withBean("ownChat", OwnChat.class, () -> own).run(context -> {
            Assistant assistant = context.getBean(Assistant.class);

            assertThat(context).hasNotFailed();
            assertThat(assistant.chat()).isSameAs(own);
            assertThat(assistant.chatStream()).isSameAs(own);
            assertThat(assistant.embeddings()).isNotNull();
            assertThat(context).hasSingleBean(ChatCompletionUseCase.class).hasSingleBean(ChatStreamUseCase.class);
        });
    }

    record RecordingChat(ChatCompletionUseCase delegate, List<String> modelsAsked) implements ChatCompletionUseCase {

        @Override
        public ProviderResponse complete(ChatCompletionRequest request) {
            modelsAsked.add(request.model());
            return delegate.complete(request);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DecoratedRouter {

        @Bean
        RecordingChat recordingChat(AetherRouter router) {
            return new RecordingChat(router.chatCompletion(), new CopyOnWriteArrayList<>());
        }
    }

    @Test
    void anApplicationBeanCanDecorateTheStartersRouterInsteadOfReplacingIt() {
        runner.withUserConfiguration(DecoratedRouter.class).run(context -> {
            Assistant assistant = context.getBean(Assistant.class);
            RecordingChat recording = context.getBean(RecordingChat.class);

            assertThat(context).hasNotFailed();
            assertThat(assistant.chat()).isSameAs(recording);
            assertThat(context).hasSingleBean(ChatCompletionUseCase.class);
            assertThat(servedBy(assistant.chat().complete(chat("echo")))).isEqualTo("echo");
            assertThat(recording.modelsAsked()).containsExactly("echo");
            assertThat(streamed(assistant.chatStream().stream(chat("echo")))).isNotEmpty();
        });
    }

    /** What a test slice does: the application's own wrappers of the starter's router stay in place and get the replacement. */
    @Test
    void anApplicationRouterReplacesTheStartersAndServesEveryUseCaseIncludingTheDecoratedOne() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("scripted answer").embeds(3));

        runner.withUserConfiguration(DecoratedRouter.class)
                .withBean(AetherRouter.class, () -> AetherRouter.of(gateway, gateway, gateway, gateway::forgetFailures))
                .withPropertyValues(NO_ROUTING_FILE)
                .run(context -> {
                    Assistant assistant = context.getBean(Assistant.class);

                    assertThat(context).hasNotFailed().hasSingleBean(AetherRouter.class);
                    assertThat(assistant.chat()).isInstanceOf(RecordingChat.class);
                    assertThat(servedBy(assistant.chat().complete(chat("support")))).isEqualTo("primary");
                    assertThat(streamed(assistant.chatStream().stream(chat("support")))).isNotEmpty();
                    assertThat(assistant.embeddings().embed(embedding("support"))).isInstanceOf(EmbeddingOutcome.Success.class);
                    assertThat(gateway.calls()).hasSize(3);
                });
    }

    @Test
    void byDefaultEachUseCaseIsExactlyOneBeanAndAllThreeAreInjectableByType() {
        runner.run(context -> {
            Assistant assistant = context.getBean(Assistant.class);

            assertThat(context).hasNotFailed();
            assertThat(context)
                    .hasSingleBean(ChatCompletionUseCase.class)
                    .hasSingleBean(ChatStreamUseCase.class)
                    .hasSingleBean(EmbeddingUseCase.class);
            assertThat(servedBy(assistant.chat().complete(chat("echo")))).isEqualTo("echo");
            assertThat(streamed(assistant.chatStream().stream(chat("echo")))).isNotEmpty();
        });
    }

    @Test
    void theStartersUseCasesReportEveryAttemptToTheCallersObserver() {
        runner.run(context -> {
            Assistant assistant = context.getBean(Assistant.class);
            List<ProviderAttempt> completionAttempts = new CopyOnWriteArrayList<>();
            List<ProviderAttempt> streamAttempts = new CopyOnWriteArrayList<>();

            assistant.chat().complete(chat("echo"), recordingInto(completionAttempts));
            streamed(assistant.chatStream().stream(chat("echo"), recordingInto(streamAttempts)));

            assertThat(completionAttempts).extracting(ProviderAttempt::provider).containsExactly("echo");
            assertThat(streamAttempts).extracting(ProviderAttempt::provider).containsExactly("echo");
        });
    }

    private static ProviderAttemptObserver recordingInto(List<ProviderAttempt> attempts) {
        return attempt -> {
            attempts.add(attempt);
            return outcome -> {
            };
        };
    }

    private static String servedBy(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        return ((ProviderResponse.Completion) response).servedByProvider();
    }

    private static List<ProviderResponse.StreamChunk> streamed(Flow.Publisher<ProviderResponse.StreamChunk> publisher) {
        return Flux.from(JdkFlowAdapter.flowPublisherToFlux(publisher)).collectList().block(Duration.ofSeconds(10));
    }

    private static ProviderResponse answer(String source) {
        return new ProviderResponse.ProviderError("application_stub", "answered by " + source, 418, false);
    }

    private static ChatCompletionRequest chat(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hello")), false);
    }

    private static EmbeddingRequest embedding(String model) {
        return new EmbeddingRequest(model, List.of("hello"), null);
    }

    /** A new lambda for each call is still one observer in the code, and is not logged as if it were a new one. */
    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void anObserverThatAlwaysFailsDoesNotFillTheLog(org.springframework.boot.test.system.CapturedOutput output) {
        runner.run(context -> {
            ChatCompletionUseCase chat = context.getBean(ChatCompletionUseCase.class);
            for (int call = 0; call < 20; call++) {
                String told = "call " + call;
                assertThat(servedBy(chat.complete(chat("echo"), attempt -> {
                    throw new IllegalStateException("observer broke on " + told);
                }))).isEqualTo("echo");
            }
        });

        assertThat(output.getAll().split("observer broke on", -1)).hasSize(2);
        assertThat(output).contains("observer broke on call 0", "\tat com.aether.gateway.starter.ApplicationUseCaseBeansTest");
    }
}
