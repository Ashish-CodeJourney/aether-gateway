package com.aether.gateway.core.domain.batch;

import com.aether.gateway.core.domain.ChatCompletionRequest;

/** One line of a batch, as a domain request with the provider's model already set. */
public record BatchRequest(String customId, ChatCompletionRequest request) {
}
