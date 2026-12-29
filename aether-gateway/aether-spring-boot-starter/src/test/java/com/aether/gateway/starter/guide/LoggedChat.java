package com.aether.gateway.starter.guide;

import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.starter.AetherRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class LoggedChat {

    private static final Logger log = LoggerFactory.getLogger(LoggedChat.class);

    @Bean
    ChatCompletionUseCase chat(AetherRouter router) {
        ChatCompletionUseCase delegate = router.chatCompletion();
        return request -> {
            log.info("Asking {}", request.model());
            return delegate.complete(request);
        };
    }
}
