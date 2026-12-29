package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.stereotype.Service;

@Service
record StrictAssistant(ChatCompletionUseCase chat) {

    ProviderResponse sameAnswerEveryTime(String question) {
        return chat.complete(ChatCompletionRequest.builder("smart")
                .user(question)
                .seed(7)
                .frequencyPenalty(0.5)
                .strictParameters()
                .build());
    }
}
