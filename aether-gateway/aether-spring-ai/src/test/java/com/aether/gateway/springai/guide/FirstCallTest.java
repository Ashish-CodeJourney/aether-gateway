package com.aether.gateway.springai.guide;

import com.aether.gateway.springai.AetherChatModel;
import com.aether.gateway.springai.AetherChatOptions;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

import static org.assertj.core.api.Assertions.assertThat;

/** The Spring AI example of the starter guide. */
class FirstCallTest {

    @Test
    void aChatClientAsksThroughTheRouter() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("Five days"));
        AetherChatModel model = AetherChatModel.builder().chat(gateway).stream(gateway)
                .defaultOptions(AetherChatOptions.builder().model("smart").build()).build();

        assertThat(new ChatClientAssistant(ChatClient.builder(model)).ask("How long do refunds take?")).isEqualTo("Five days");
    }
}
