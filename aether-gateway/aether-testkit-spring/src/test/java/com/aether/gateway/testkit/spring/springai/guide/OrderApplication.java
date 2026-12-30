package com.aether.gateway.testkit.spring.springai.guide;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;

/** The application the guide's test for Spring AI is about. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration(excludeName = {
        "com.aether.gateway.starter.AetherAutoConfiguration", "com.aether.gateway.springai.AetherSpringAiAutoConfiguration"})
class OrderApplication {

    static final class NeverAsked implements ChatModel {

        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().model("claude-haiku-5-5").build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new AssertionError("replay must not ask the model");
        }
    }

    @Bean
    ChatModel chatModel() {
        return new NeverAsked();
    }

    @Bean
    OrderAssistant orderAssistant(ChatClient.Builder client) {
        return new OrderAssistant(client.build());
    }
}

final class Orders {

    @Tool(description = "Cancels an order")
    public String cancelOrder(String orderId) {
        return "order " + orderId + " cancelled";
    }
}

record OrderAssistant(ChatClient client) {

    String ask(String question) {
        return client.prompt().system("You help with orders.").user(question).tools(new Orders()).call().content();
    }
}
