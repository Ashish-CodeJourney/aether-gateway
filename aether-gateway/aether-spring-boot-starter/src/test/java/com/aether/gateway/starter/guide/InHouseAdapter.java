package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;

import java.util.List;
import java.util.concurrent.Flow;

/** Stands for an application's own adapter: it says what it was built with instead of calling a model. */
record InHouseAdapter(String providerName, String baseUrl, String apiKey) implements ProviderAdapter {

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        return new ProviderResponse.Completion(new ChatCompletionResponse("in-house-1", "chat.completion", 1, request.model(),
                List.of(new ChatCompletionChoice(0, ChatMessage.assistant("key " + apiKey), "stop")), Usage.of(1, 1)));
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        throw new UnsupportedOperationException();
    }
}
