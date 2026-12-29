package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;

import java.util.Objects;
import java.util.concurrent.Flow;

/**
 * The starter's own router: the three use cases it serves from
 * {@code routing.yaml}, with its circuit breakers, bulkheads and retries.
 *
 * <p>Most applications never need this type: inject
 * {@link ChatCompletionUseCase}, {@link ChatStreamUseCase} or
 * {@link EmbeddingUseCase}. It is for an application that defines its own
 * bean of one of those types to wrap the starter's implementation rather
 * than replace it (logging, caching, a default model), since the
 * starter's bean of that type then backs off:
 *
 * <pre>{@code
 * @Bean
 * ChatCompletionUseCase loggedChat(AetherRouter router) {
 *     ChatCompletionUseCase delegate = router.chatCompletion();
 *     return request -> {
 *         log.info("Asking {}", request.model());
 *         return delegate.complete(request);
 *     };
 * }
 * }</pre>
 *
 * <p>It implements none of the use cases itself, so it is never a second
 * candidate for them. The routing file is read when this bean is first
 * needed: an application that replaces all three use cases, such as a
 * test on the TestKit gateway, never loads it.
 */
public final class AetherRouter {

    private final ChatCompletionUseCase chatCompletion;
    private final ChatStreamUseCase chatStream;
    private final EmbeddingUseCase embedding;
    private final Runnable forgetFailures;

    AetherRouter(ResilientRouter chat, ResilientEmbeddingRouter embedding) {
        this(chat, chat, embedding, () -> {
            chat.forgetFailures();
            embedding.forgetFailures();
        });
    }

    private AetherRouter(ChatCompletionUseCase chatCompletion, ChatStreamUseCase chatStream, EmbeddingUseCase embedding, Runnable forgetFailures) {
        this.chatCompletion = new ChatCompletionOnly(chatCompletion);
        this.chatStream = new ChatStreamOnly(chatStream);
        this.embedding = new EmbeddingOnly(embedding);
        this.forgetFailures = forgetFailures;
    }

    /**
     * A router that serves the use cases with these instead. Declared as
     * a bean it takes the place of the starter's own, also under the
     * application's beans that wrap it, and the routing file is not read.
     * It is for tests and for tools that build on the starter.
     *
     * @param forgetFailures what {@link #forgetFailures()} does, as only the caller knows what stands behind these
     */
    public static AetherRouter of(ChatCompletionUseCase chatCompletion, ChatStreamUseCase chatStream, EmbeddingUseCase embedding,
                                  Runnable forgetFailures) {
        return new AetherRouter(chatCompletion, chatStream, embedding, Objects.requireNonNull(forgetFailures, "forgetFailures"));
    }

    /** Non-streamed chat completions through the route's provider chain. */
    public ChatCompletionUseCase chatCompletion() {
        return chatCompletion;
    }

    /** Streamed chat completions through the same chain, circuit breakers and bulkheads. */
    public ChatStreamUseCase chatStream() {
        return chatStream;
    }

    /** Embeddings through the same chain, circuit breakers and bulkheads. */
    public EmbeddingUseCase embedding() {
        return embedding;
    }

    /**
     * Forgets what earlier calls taught the router about the providers,
     * for a test that shares its Spring context with others: every circuit
     * breaker is closed with nothing counted, and no provider is passed
     * over because it had asked for a wait. Bulkheads are left as they
     * are, as they hold only the calls in flight, whose slots come back
     * when they end.
     */
    public void forgetFailures() {
        forgetFailures.run();
    }

    private record ChatCompletionOnly(ChatCompletionUseCase router) implements ChatCompletionUseCase {

        @Override
        public ProviderResponse complete(ChatCompletionRequest request) {
            return router.complete(request);
        }

        @Override
        public ProviderResponse complete(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
            return router.complete(request, attempts);
        }
    }

    private record ChatStreamOnly(ChatStreamUseCase router) implements ChatStreamUseCase {

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request) {
            return router.stream(request);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
            return router.stream(request, attempts);
        }
    }

    private record EmbeddingOnly(EmbeddingUseCase router) implements EmbeddingUseCase {

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return router.embed(request);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request, ProviderAttemptObserver attempts) {
            return router.embed(request, attempts);
        }
    }
}
