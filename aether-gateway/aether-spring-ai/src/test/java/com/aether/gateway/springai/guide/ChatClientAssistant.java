package com.aether.gateway.springai.guide;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

@Service
record ChatClientAssistant(ChatClient.Builder chatClientBuilder) {

    String ask(String question) {
        return chatClientBuilder.build().prompt().user(question).call().content();
    }
}
