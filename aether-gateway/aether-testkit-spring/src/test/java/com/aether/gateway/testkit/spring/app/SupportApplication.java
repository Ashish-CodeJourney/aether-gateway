package com.aether.gateway.testkit.spring.app;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.List;

/** An application on the starter that knows nothing about tests. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class SupportApplication {

    public record Assistant(ChatCompletionUseCase chat) {

        public String answer(String question) {
            return switch (chat.complete(new ChatCompletionRequest("support", List.of(new ChatMessage("user", question)), false))) {
                case ProviderResponse.Completion completion -> completion.response().choices().getFirst().message().content();
                case ProviderResponse.ProviderError failure -> "Sorry, we cannot answer now (" + failure.errorCode() + ")";
                case ProviderResponse.StreamChunk ignored -> throw new IllegalStateException("not streamed");
            };
        }

        /** What an application's catch-all does. */
        public String answerWhateverHappens(String question) {
            try {
                return answer(question);
            } catch (Throwable everything) {
                return "Sorry";
            }
        }
    }

    @Bean
    Assistant assistant(ChatCompletionUseCase chat) {
        return new Assistant(chat);
    }
}
