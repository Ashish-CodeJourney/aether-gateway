package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.stereotype.Service;

@Service
record Assistant(ChatCompletionUseCase chat) {

    String ask(String question) {
        ChatCompletionRequest request = ChatCompletionRequest.builder("smart")   // a route alias in routing.yaml
                .system("You are the assistant of an online shop. Answer briefly.")
                .user(question)
                .temperature(0.2)
                .maxTokens(500)
                .build();

        return switch (chat.complete(request)) {
            case ProviderResponse.Completion answer -> answer.message().content();
            case ProviderResponse.ProviderError error -> throw new IllegalStateException(error.errorCode() + ": " + error.message());
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("only a stream has chunks");
        };
    }
}
