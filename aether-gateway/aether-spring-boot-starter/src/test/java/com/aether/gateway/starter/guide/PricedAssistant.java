package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

@Service
class PricedAssistant {

    private static final Logger log = LoggerFactory.getLogger(PricedAssistant.class);

    private final ChatCompletionUseCase chat;
    private final CostEstimator costs;

    PricedAssistant(ChatCompletionUseCase chat, CostEstimator costs) {
        this.chat = chat;
        this.costs = costs;
    }

    ProviderResponse ask(ChatCompletionRequest request) {
        ProviderResponse response = chat.complete(request);
        if (response instanceof ProviderResponse.Completion answer) {
            Usage usage = answer.response().usage();
            Optional<BigDecimal> usd = costs.estimate(answer).amountUsd();
            log.info("{}/{} used {} tokens, cost {}, ignored {}", answer.servedByProvider(), answer.servedModel(),
                    usage.totalTokens(), usd.map(cost -> cost + " USD").orElse("unknown"), answer.ignoredParameters());
        }
        return response;
    }
}
