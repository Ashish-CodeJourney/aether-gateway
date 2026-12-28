package com.example.support;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimate;
import java.util.List;

/** One reply from the model: either the final text or a request to run tools. */
record Turn(String text, List<ToolCall> toolCalls, Usage usage, String provider, String model, CostEstimate cost) {

    private static final Usage NOT_REPORTED = new Usage(0, 0, 0);

    Turn {
        toolCalls = List.copyOf(toolCalls);
        usage = usage == null ? NOT_REPORTED : usage;
    }

    static Turn of(ProviderResponse.Completion completion, CostEstimate cost) {
        ChatMessage message = completion.response().choices().getFirst().message();
        return new Turn(
                message.content(),
                message.toolCalls(),
                completion.response().usage(),
                completion.servedByProvider(),
                completion.servedModel(),
                cost);
    }

    ChatMessage asAssistantMessage() {
        return new ChatMessage("assistant", text, toolCalls, null);
    }
}
