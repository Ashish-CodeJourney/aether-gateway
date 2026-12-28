package com.aether.gateway.springai;

import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.starter.AetherAutoConfiguration;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AetherSpringAiAutoConfigurationTest {

    private final ApplicationContextRunner withTheStarter = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class, AetherSpringAiAutoConfiguration.class));

    private final ApplicationContextRunner withoutTheStarter = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherSpringAiAutoConfiguration.class));

    @Configuration(proxyBeanMethods = false)
    static class OwnModels {

        @Bean
        AetherChatModel ownChatModel(ChatCompletionUseCase chat, ChatStreamUseCase stream) {
            return AetherChatModel.builder().chat(chat).stream(stream)
                    .defaultOptions(AetherChatOptions.builder().model("own").build()).build();
        }

        @Bean
        AetherEmbeddingModel ownEmbeddingModel(EmbeddingUseCase embeddings) {
            return AetherEmbeddingModel.builder().embeddings(embeddings)
                    .defaultOptions(EmbeddingOptions.builder().model("own").build()).build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TestGatewayInsteadOfTheStarter {

        @Bean
        AetherTestGateway gateway() {
            return AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("from the test gateway").embeds(4));
        }
    }

    @Test
    void registersAChatModelAndAnEmbeddingModelOnTheStartersUseCases() {
        withTheStarter.run(context -> {
            assertThat(context).hasSingleBean(ChatModel.class).hasSingleBean(AetherChatModel.class);
            assertThat(context).hasSingleBean(EmbeddingModel.class).hasSingleBean(AetherEmbeddingModel.class);
        });
    }

    @Test
    void thePropertiesAreTheModelsDefaultOptions() {
        withTheStarter.withPropertyValues(
                "aether.spring-ai.chat.options.model=support",
                "aether.spring-ai.chat.options.frequency-penalty=0.5",
                "aether.spring-ai.chat.options.presence-penalty=-0.5",
                "aether.spring-ai.chat.options.parallel-tool-calls=false",
                "aether.spring-ai.chat.options.strict-parameters=true").run(context ->
                assertThat(context.getBean(AetherChatModel.class).getOptions()).isEqualTo(AetherChatOptions.builder().model("support")
                        .frequencyPenalty(0.5).presencePenalty(-0.5).parallelToolCalls(false).strictParameters(true).build()));
    }

    @Test
    void staysOutWhenNoAetherUseCasesAreDefined() {
        withoutTheStarter.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ChatModel.class).doesNotHaveBean(EmbeddingModel.class);
        });
    }

    @Test
    void staysOutWhenSpringAiIsNotOnTheClasspath() {
        withTheStarter.withClassLoader(new FilteredClassLoader(ChatModel.class)).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(AetherSpringAiAutoConfiguration.class);
            assertThat(context).hasSingleBean(ChatCompletionUseCase.class);
        });
    }

    @Test
    void backsOffForModelsTheApplicationDefines() {
        withTheStarter.withUserConfiguration(OwnModels.class).run(context -> {
            assertThat(context).hasSingleBean(AetherChatModel.class).hasSingleBean(AetherEmbeddingModel.class);
            assertThat(context.getBean(AetherChatModel.class).getOptions().getModel()).isEqualTo("own");
            assertThat(context.getBean(AetherEmbeddingModel.class)).isSameAs(context.getBean("ownEmbeddingModel"));
        });
    }

    @Test
    void springAisModelSelectorsTurnEachModelOff() {
        withTheStarter.withPropertyValues("spring.ai.model.chat=openai").run(context -> {
            assertThat(context).doesNotHaveBean(ChatModel.class);
            assertThat(context).hasSingleBean(AetherEmbeddingModel.class);
        });
        withTheStarter.withPropertyValues("spring.ai.model.embedding=none").run(context -> {
            assertThat(context).hasSingleBean(AetherChatModel.class);
            assertThat(context).doesNotHaveBean(EmbeddingModel.class);
        });
        withTheStarter.withPropertyValues("spring.ai.model.chat=aether", "spring.ai.model.embedding=aether").run(context -> {
            assertThat(context).hasSingleBean(AetherChatModel.class).hasSingleBean(AetherEmbeddingModel.class);
        });
    }

    @Test
    void bindsTheDefaultOptionsFromProperties() {
        withTheStarter.withPropertyValues(
                        "aether.spring-ai.chat.options.model=support",
                        "aether.spring-ai.chat.options.temperature=0.2",
                        "aether.spring-ai.chat.options.top-p=0.9",
                        "aether.spring-ai.chat.options.top-k=40",
                        "aether.spring-ai.chat.options.max-tokens=512",
                        "aether.spring-ai.chat.options.stop-sequences=END,STOP",
                        "aether.spring-ai.chat.options.seed=7",
                        "aether.spring-ai.embedding.options.model=embed",
                        "aether.spring-ai.embedding.options.dimensions=256")
                .run(context -> {
                    assertThat(context.getBean(AetherChatModel.class).getOptions()).isEqualTo(AetherChatOptions.builder()
                            .model("support").temperature(0.2).topP(0.9).topK(40).maxTokens(512)
                            .stopSequences(List.of("END", "STOP")).seed(7L).build());
                    assertThat(context.getBean(AetherEmbeddingModel.class).dimensions()).isEqualTo(256);
                });
    }

    @Test
    void withoutPropertiesTheDefaultOptionsAreEmpty() {
        withTheStarter.run(context ->
                assertThat(context.getBean(AetherChatModel.class).getOptions()).isEqualTo(AetherChatOptions.builder().build()));
    }

    @Test
    void springAisChatClientBuilderIsBuiltOnTheAetherModel() {
        withTheStarter
                .withConfiguration(AutoConfigurations.of(ToolCallingAutoConfiguration.class, ChatClientAutoConfiguration.class))
                .withPropertyValues("aether.spring-ai.chat.options.model=echo")
                .run(context -> {
                    String answer = context.getBean(ChatClient.Builder.class).build().prompt().user("hello").call().content();

                    assertThat(answer).isEqualTo("Echo: hello");
                });
    }

    @Test
    void anyBeanOfTheUseCasesWillDoSoATestCanSwapTheStarterForTheTestGateway() {
        withoutTheStarter.withUserConfiguration(TestGatewayInsteadOfTheStarter.class)
                .withPropertyValues("aether.spring-ai.chat.options.model=support", "aether.spring-ai.embedding.options.model=embed")
                .run(context -> {
                    assertThat(context.getBean(ChatModel.class).call("hello")).isEqualTo("from the test gateway");
                    assertThat(context.getBean(EmbeddingModel.class).embed("hello")).hasSize(4);
                });
    }
}
