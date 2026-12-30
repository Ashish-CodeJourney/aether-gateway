package com.aether.gateway.testkit.spring;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;

import static org.assertj.core.api.Assertions.assertThat;

/** A replaying application starts without a key whichever provider's model it uses, and keeps that model's own options. */
class EverySpringAiProviderTest {

    @ParameterizedTest
    @ValueSource(strings = {"openai", "anthropic", "mistral", "deepseek", "ollama", "google-genai"})
    void startsWithoutAKeyAndPutsTheCassetteInFront(String provider) {
        new ApplicationContextRunner()
                .withInitializer(context -> new ChatModelCassettesCustomizer(true).customizeContext(context, null))
                .withPropertyValues("spring.ai.model.chat=" + provider)
                .withUserConfiguration(OrderAssistantApplication.class)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ChatModel.class);
                    assertThat(context.getBean(ChatModel.class)).isInstanceOf(CassetteChatModel.class);
                    assertThat(context.getBean(ChatModel.class).getOptions().getClass().getName())
                            .containsIgnoringCase(provider.replace("google-genai", "google"));
                });
    }
}
