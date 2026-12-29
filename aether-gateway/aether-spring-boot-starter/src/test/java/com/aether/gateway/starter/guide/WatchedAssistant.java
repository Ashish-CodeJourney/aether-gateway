package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class WatchedAssistant {

    private static final Logger log = LoggerFactory.getLogger(WatchedAssistant.class);

    private static final ProviderAttemptObserver LOG_FAILURES = attempt -> outcome -> {
        if (!AttemptOutcome.served().equals(outcome)) {
            log.warn("Attempt {} on {}/{} {}: {}", attempt.number(), attempt.provider(), attempt.model(),
                    outcome.outcome(), outcome.errorType().orElse("unknown"));
        }
    };

    private final ChatCompletionUseCase chat;

    WatchedAssistant(ChatCompletionUseCase chat) {
        this.chat = chat;
    }

    ProviderResponse ask(ChatCompletionRequest request) {
        return chat.complete(request, LOG_FAILURES);
    }
}
