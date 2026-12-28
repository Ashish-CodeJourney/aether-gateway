package com.example.support;

import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.testkit.AetherTestGateway;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

final class Assistants {

    static final int MAX_TOOL_ROUNDS = 3;
    static final Duration STREAM_TIMEOUT = Duration.ofMillis(200);

    /** Only the primary running "support" has a price: 1 USD per million prompt tokens, 2 USD per million completion tokens. */
    static final CostEstimator COSTS = new CostEstimator((provider, model) -> "primary".equals(provider) && "support".equals(model)
            ? Optional.of(new ModelPricing(provider, model, new BigDecimal("1.00"), new BigDecimal("2.00")))
            : Optional.empty());

    private Assistants() {
    }

    static SupportAssistant assistantOn(AetherTestGateway gateway) {
        return assistantOn(gateway, gateway);
    }

    static SupportAssistant assistantOn(ChatCompletionUseCase chat, ChatStreamUseCase chatStream) {
        return new SupportAssistant(
                chat,
                chatStream,
                new OrderLookupTool(new OrderRepository(), JsonMapper.builder().build()),
                COSTS,
                new SupportProperties("support", MAX_TOOL_ROUNDS, STREAM_TIMEOUT));
    }
}
