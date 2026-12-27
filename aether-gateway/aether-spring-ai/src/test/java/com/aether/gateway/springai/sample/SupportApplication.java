package com.aether.gateway.springai.sample;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.RequestMatchers.request;

/**
 * What an application looks like: the starter, aether-spring-ai and
 * Spring AI's ChatClient, and nothing Aether-specific in its own code.
 * The two providers of the "support" route are scripted in-process; the
 * primary is always down.
 */
@SpringBootApplication
public class SupportApplication {

    public static final class Orders {

        private final List<Integer> lookedUp = new CopyOnWriteArrayList<>();

        @Tool(name = "lookup_order", description = "Looks up the status of an order")
        String lookupOrder(int orderId) {
            lookedUp.add(orderId);
            return "shipped";
        }

        public List<Integer> lookedUp() {
            return List.copyOf(lookedUp);
        }
    }

    public record SupportAssistant(ChatClient chat, Orders orders) {

        public String answer(String question) {
            return chat.prompt().user(question).call().content();
        }

        public Flux<String> answerStreaming(String question) {
            return chat.prompt().user(question).stream().content();
        }

        public String answerWithTools(String question) {
            return chat.prompt().user(question).tools(orders).call().content();
        }
    }

    @Bean
    Orders orders() {
        return new Orders();
    }

    @Bean
    SupportAssistant supportAssistant(ChatClient.Builder builder, Orders orders) {
        return new SupportAssistant(builder.defaultSystem("You are a support agent").build(), orders);
    }

    @Bean
    ProviderAdapterFactory scriptedProviders() {
        Map<String, MockLlm> scripted = Map.of("primary", alwaysDown(), "fallback", answering());
        return (provider, context) -> "scripted".equals(provider.type())
                ? Optional.ofNullable(scripted.get(provider.name()))
                : Optional.empty();
    }

    private static MockLlm alwaysDown() {
        return MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
    }

    private static MockLlm answering() {
        MockLlm fallback = MockLlm.named("fallback");
        fallback.when(request().matching("carries a tool result", SupportApplication::carriesAToolResult)).thenReply("Order 42 has shipped");
        fallback.when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{\"orderId\":42}");
        fallback.when(anyRequest()).thenReply(Reply.text("Refunds take five days").streamedAs(Streaming.byWord()));
        return fallback;
    }

    private static boolean carriesAToolResult(ChatCompletionRequest request) {
        return request.messages().stream().anyMatch(message -> "tool".equals(message.role()));
    }
}
