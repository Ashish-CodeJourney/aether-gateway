package com.example.support;

import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.testkit.AetherTestGateway;
import java.math.BigDecimal;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

final class Assistants {

    static final int MAX_TOOL_ROUNDS = 3;

    /** Only the primary has a price: 1 USD per million prompt tokens, 2 USD per million completion tokens. */
    static final CostModelPort PRICES = (provider, model) -> "primary".equals(provider)
            ? Optional.of(new ModelPricing(provider, model, new BigDecimal("1.00"), new BigDecimal("2.00")))
            : Optional.empty();

    private Assistants() {
    }

    static SupportAssistant assistantOn(AetherTestGateway gateway) {
        return new SupportAssistant(
                gateway,
                gateway,
                new OrderLookupTool(new OrderRepository(), JsonMapper.builder().build()),
                PRICES,
                new SupportProperties("support", MAX_TOOL_ROUNDS));
    }
}
