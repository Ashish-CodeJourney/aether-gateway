package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderTokenCount;

import java.util.Optional;

/**
 * Driving port for {@code POST /v1/messages/count_tokens}. Empty means no
 * provider on the route could count (none has a counting API, or every
 * attempt failed); the caller then falls back to its own estimate.
 */
public interface TokenCountUseCase {
    Optional<ProviderTokenCount> countInputTokens(ChatCompletionRequest request);
}
