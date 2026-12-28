package com.aether.gateway.testkit.spring.app;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A Spring AI application that does not use Aether at all. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration(excludeName = {
        "com.aether.gateway.starter.AetherAutoConfiguration", "com.aether.gateway.springai.AetherSpringAiAutoConfiguration"})
public class OrderAssistantApplication {

    public static final class Orders {

        private final List<String> cancelled = new CopyOnWriteArrayList<>();

        @Tool(description = "Cancels an order")
        public String cancelOrder(String orderId) {
            cancelled.add(orderId);
            return "order " + orderId + " cancelled";
        }

        public List<String> cancelled() {
            return List.copyOf(cancelled);
        }
    }

    public record OrderAssistant(ChatClient client, Orders orders) {

        public String ask(String question) {
            return client.prompt().system("You help with orders.").user(question).tools(orders).call().content();
        }

        public Flux<String> stream(String question) {
            return client.prompt().user(question).stream().content();
        }
    }

    @Bean
    Orders orders() {
        return new Orders();
    }

    @Bean
    OrderAssistant orderAssistant(ChatClient.Builder client, Orders orders) {
        return new OrderAssistant(client.build(), orders);
    }
}
