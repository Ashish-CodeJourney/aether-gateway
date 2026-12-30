package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatMessage;
import org.springframework.ai.chat.messages.AssistantMessage;

import java.util.List;
import java.util.Map;

/**
 * An answer that remembers the gateway's own message, for whoever knows
 * that message by the object, as a recording of the TestKit does. It
 * looks and is stored like any other message: nothing is in its metadata
 * and nothing can be read from it.
 */
final class GatewayAnswer extends AssistantMessage {

    private final ChatMessage answer;

    GatewayAnswer(ChatMessage answer) {
        super(answer.content(), Map.of(), ChatResponses.toolCalls(answer.toolCalls()), List.of());
        this.answer = answer;
    }

    /** The gateway's own message if it is exactly what is about to be sent for this one, and otherwise what is about to be sent. */
    static ChatMessage ownOrBuilt(AssistantMessage message, ChatMessage built) {
        return message instanceof GatewayAnswer known && known.answer.equals(built) ? known.answer : built;
    }
}
