package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The outcome of a chat call, with shortcuts for what a test usually
 * reads. The accessors for a successful answer fail the test with the
 * provider error when the call did not succeed.
 */
public record ChatResult(ProviderResponse response) {

    /** True when the call produced a completion. */
    public boolean succeeded() {
        return response instanceof ProviderResponse.Completion;
    }

    /** The completion. Fails if the call ended in an error. */
    public ChatCompletionResponse completion() {
        return switch (response) {
            case ProviderResponse.Completion completion -> completion.response();
            case ProviderResponse.ProviderError failure -> throw new AssertionError(
                    "Expected a completion but the call failed with " + failure.errorCode()
                            + " (HTTP " + failure.httpStatus() + "): " + failure.message());
            case ProviderResponse.StreamChunk chunk -> throw new AssertionError("Expected a completion but got a stream chunk");
        };
    }

    /** The assistant's text. Fails if the call ended in an error. */
    public String text() {
        return completion().choices().get(0).message().content();
    }

    /** The tool calls the assistant asked for. Fails if the call ended in an error. */
    public List<ToolCall> toolCalls() {
        return completion().choices().get(0).message().toolCalls();
    }

    /** The finish reason. Fails if the call ended in an error. */
    public String finishReason() {
        return completion().choices().get(0).finishReason();
    }

    /** The reported token usage. Fails if the call ended in an error. */
    public Usage usage() {
        return completion().usage();
    }

    /** The error the call ended in, if it did. */
    public Optional<ProviderResponse.ProviderError> error() {
        return response instanceof ProviderResponse.ProviderError failure ? Optional.of(failure) : Optional.empty();
    }

    /** The parameters the request set and the provider that answered has no equivalent for. Empty for a call that failed. */
    public Set<RequestParameter> ignoredParameters() {
        return response instanceof ProviderResponse.Completion completion ? completion.ignoredParameters() : Set.of();
    }

    /**
     * The upstream model the serving provider was called with, which prices
     * are listed by. {@code completion().model()} is the name the provider
     * reported, which may differ. Empty when no gateway or provider served
     * the call.
     */
    public Optional<String> servedModel() {
        return response instanceof ProviderResponse.Completion completion
                ? Optional.ofNullable(completion.servedModel())
                : Optional.empty();
    }

    /** The provider that served the call, when it came through a gateway and one did. */
    public Optional<String> servedBy() {
        return response instanceof ProviderResponse.Completion completion
                ? Optional.ofNullable(completion.servedByProvider())
                : Optional.empty();
    }
}
