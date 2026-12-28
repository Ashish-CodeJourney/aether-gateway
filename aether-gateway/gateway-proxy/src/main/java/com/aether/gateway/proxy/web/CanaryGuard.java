package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.canary.Canary;
import com.aether.gateway.core.domain.canary.CanaryMode;

/**
 * Issue #114: one request's canary. The marker is added only to the request sent to the provider, so the
 * cache key never sees it, and is stripped from any response before that response is cached or returned.
 */
record CanaryGuard(String route, CanaryMode mode, Canary canary) {

    static final String ERROR_CODE = "canary_leak";
    static final CanaryGuard OFF = new CanaryGuard(null, CanaryMode.OFF, null);

    static CanaryGuard of(String route, CanaryMode mode) {
        return mode == CanaryMode.OFF ? OFF : new CanaryGuard(route, mode, Canary.random());
    }

    boolean active() {
        return mode != CanaryMode.OFF;
    }

    ChatCompletionRequest outbound(ChatCompletionRequest request) {
        return active() ? canary.injectInto(request) : request;
    }

    boolean leakedIn(ProviderResponse response) {
        return active() && response instanceof ProviderResponse.Completion completion
                && completion.response().choices().stream().anyMatch(choice -> choice.message() != null && canary.leakedIn(choice.message().content()));
    }

    ProviderResponse strip(ProviderResponse response) {
        if (!active() || !(response instanceof ProviderResponse.Completion completion)) {
            return response;
        }
        ChatCompletionResponse body = completion.response();
        var choices = body.choices().stream().map(this::strip).toList();
        return new ProviderResponse.Completion(new ChatCompletionResponse(body.id(), body.object(), body.created(), body.model(), choices, body.usage()),
                completion.servedByProvider(), ReportedAttempts.of(completion), completion.failoverChain(), completion.upstreamAttempts(),
                completion.servedModel(), completion.cacheHit(), completion.ignoredParameters());
    }

    private ChatCompletionChoice strip(ChatCompletionChoice choice) {
        ChatMessage message = choice.message();
        if (message == null) {
            return choice;
        }
        return new ChatCompletionChoice(choice.index(), new ChatMessage(message.role(), canary.strip(message.content()), message.toolCalls(),
                message.toolCallId(), message.cacheControl(), message.thinkingBlocks(), message.attachments()), choice.finishReason());
    }

    String strip(String text) {
        return active() ? canary.strip(text) : text;
    }

    Canary.Scanner scanner() {
        return active() ? canary.scanner() : null;
    }
}
