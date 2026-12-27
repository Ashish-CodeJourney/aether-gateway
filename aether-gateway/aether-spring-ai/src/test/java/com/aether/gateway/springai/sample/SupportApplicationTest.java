package com.aether.gateway.springai.sample;

import com.aether.gateway.springai.AetherChatModel;
import com.aether.gateway.springai.AetherMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #191's acceptance test: a Spring Boot application builds a
 * ChatClient on the Aether ChatModel, is answered by the fallback
 * provider when the primary fails, streams a reply and completes a tool
 * call, without a network.
 */
@SpringBootTest(classes = SupportApplication.class, properties = {
        "aether.routing.location=classpath:support-routing.yaml",
        "aether.spring-ai.chat.options.model=support"})
class SupportApplicationTest {

    @Autowired
    SupportApplication.SupportAssistant assistant;

    @Autowired
    ChatModel chatModel;

    @Test
    void theChatModelOfTheApplicationIsAethers() {
        assertThat(chatModel).isInstanceOf(AetherChatModel.class);
    }

    @Test
    void theFallbackProviderAnswersWhenThePrimaryFails() {
        ChatResponse response = chatModel.call(new Prompt("How long do refunds take?"));

        assertThat(assistant.answer("How long do refunds take?")).isEqualTo("Refunds take five days");
        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("fallback");
        assertThat(response.getMetadata().getModel()).isEqualTo("support-small");
    }

    @Test
    void aReplyIsStreamedInChunks() {
        List<String> chunks = assistant.answerStreaming("How long do refunds take?").collectList().block(Duration.ofSeconds(10));

        assertThat(chunks).containsExactly("Refunds ", "take ", "five ", "days");
    }

    @Test
    void aToolCallIsRunByTheApplicationAndItsResultGoesBackToTheProvider() {
        assertThat(assistant.answerWithTools("Where is order 42?")).isEqualTo("Order 42 has shipped");
        assertThat(assistant.orders().lookedUp()).containsExactly(42);
    }
}
