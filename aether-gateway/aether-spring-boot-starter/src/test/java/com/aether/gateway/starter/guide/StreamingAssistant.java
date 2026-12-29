package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.port.ChatStreamUseCase;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.function.Consumer;

@Service
record StreamingAssistant(ChatStreamUseCase chatStream) {

    ProviderResponse ask(String question, Consumer<String> onText) {
        ChatCompletionRequest request = ChatCompletionRequest.builder("smart").user(question).streamed().build();

        return StreamCollector.onText(onText)          // each piece of text, as it arrives
                .within(Duration.ofMinutes(2))         // optional: a limit on the whole stream
                .collect(chatStream.stream(request));  // waits for the answer: a Completion or a ProviderError
    }
}
