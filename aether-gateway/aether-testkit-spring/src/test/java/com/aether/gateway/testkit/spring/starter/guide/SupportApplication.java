package com.aether.gateway.testkit.spring.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

import java.util.List;

/** The application the guide's tests for the starter are about. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
class SupportApplication {

    @Bean
    SupportAssistant supportAssistant(ChatCompletionUseCase chat) {
        return new SupportAssistant(chat);
    }
}

@Service
record SupportAssistant(ChatCompletionUseCase chat) {

    String answer(String question) {
        return chat.complete(new ChatCompletionRequest("support", List.of(new ChatMessage("user", question)), false))
                instanceof ProviderResponse.Completion completion ? completion.response().choices().getFirst().message().content() : "Please call us.";
    }
}
