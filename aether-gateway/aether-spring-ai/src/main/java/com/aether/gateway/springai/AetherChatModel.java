package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.Objects;

/**
 * Spring AI's {@link ChatModel} on Aether's routing. The model name of a
 * call is an Aether route, so one {@code ChatModel} gets failover,
 * retries and circuit breakers across every provider that route lists,
 * whatever their types.
 *
 * <p>It adds no retry of its own: a call that fails has already been
 * retried and failed over by the router.
 */
public final class AetherChatModel implements ChatModel {

    private final ChatCompletionUseCase chat;
    private final ChatStreamUseCase stream;
    private final AetherChatOptions defaultOptions;

    private AetherChatModel(Builder builder) {
        this.chat = Objects.requireNonNull(builder.chat, "chat use case");
        this.stream = Objects.requireNonNull(builder.stream, "stream use case");
        this.defaultOptions = builder.defaultOptions;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return switch (chat.complete(ChatRequests.from(prompt, optionsFor(prompt), false))) {
            case ProviderResponse.Completion completion -> ChatResponses.from(completion);
            case ProviderResponse.ProviderError error -> throw Failures.from(error);
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("a call that is not streamed returned a stream chunk");
        };
    }

    /**
     * Each response is one chunk of the answer, emitted when the provider
     * sends it. Nothing is sent to a provider until the result is
     * subscribed to, every subscription is a call of its own, and
     * cancelling the subscription cancels the provider call.
     */
    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        ChatCompletionRequest request = ChatRequests.from(prompt, optionsFor(prompt), true);
        return Flux.defer(() -> ChatStreams.from(stream.stream(request)));
    }

    @Override
    public AetherChatOptions getOptions() {
        return defaultOptions;
    }

    private AetherChatOptions optionsFor(Prompt prompt) {
        ChatOptions given = prompt.getOptions();
        AetherChatOptions resolved = switch (given) {
            case null -> defaultOptions;
            case AetherChatOptions own when own.getModel() != null -> own;
            case AetherChatOptions own -> own.mutate().model(defaultOptions.getModel()).build();
            default -> defaultOptions.mutate().combineWith(given.mutate()).build();
        };
        return supported(resolved);
    }

    private static AetherChatOptions supported(AetherChatOptions options) {
        if (options.getModel() == null || options.getModel().isBlank()) {
            throw new IllegalArgumentException(
                    "No model to route to: name an Aether route in the prompt's options, or set aether.spring-ai.chat.options.model");
        }
        if (options.getFrequencyPenalty() != null) {
            throw notCarried("frequencyPenalty");
        }
        if (options.getPresencePenalty() != null) {
            throw notCarried("presencePenalty");
        }
        return options;
    }

    private static IllegalArgumentException notCarried(String option) {
        return new IllegalArgumentException(
                "Aether's provider-neutral request has no " + option + "; remove the option instead of having it dropped silently");
    }

    public static final class Builder {

        private ChatCompletionUseCase chat;
        private ChatStreamUseCase stream;
        private AetherChatOptions defaultOptions = AetherChatOptions.builder().build();

        private Builder() {
        }

        /** The use case calls that are not streamed go through: the starter's bean, or the TestKit's gateway. */
        public Builder chat(ChatCompletionUseCase chat) {
            this.chat = chat;
            return this;
        }

        /** The use case streamed calls go through. */
        public Builder stream(ChatStreamUseCase stream) {
            this.stream = stream;
            return this;
        }

        /** The options of a prompt that brings none, and what {@code ChatClient} lays a request's options over. */
        public Builder defaultOptions(AetherChatOptions defaultOptions) {
            this.defaultOptions = Objects.requireNonNull(defaultOptions, "default options");
            return this;
        }

        public AetherChatModel build() {
            return new AetherChatModel(this);
        }
    }
}
