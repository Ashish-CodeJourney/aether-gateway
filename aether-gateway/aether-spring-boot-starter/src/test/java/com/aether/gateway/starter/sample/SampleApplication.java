package com.aether.gateway.starter.sample;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.List;

@SpringBootApplication
public class SampleApplication {

    @Bean
    Assistant assistant(ChatCompletionUseCase chat) {
        return new Assistant(chat);
    }

    public record Assistant(ChatCompletionUseCase chat) {

        public String ask(String question) {
            ProviderResponse response = chat.complete(
                    new ChatCompletionRequest("smart", List.of(new ChatMessage("user", question)), false));
            return switch (response) {
                case ProviderResponse.Completion completion ->
                        completion.servedByProvider() + ": " + completion.response().choices().getFirst().message().content();
                case ProviderResponse.ProviderError error -> "error: " + error.message();
                case ProviderResponse.StreamChunk chunk -> "unexpected stream chunk";
            };
        }
    }
}
