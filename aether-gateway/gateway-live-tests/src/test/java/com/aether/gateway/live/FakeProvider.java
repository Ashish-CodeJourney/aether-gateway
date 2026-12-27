package com.aether.gateway.live;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.function.Function;

/**
 * A provider that answers the way a healthy one does, with each answer
 * replaceable, so a test can show what the suite makes of one specific
 * kind of drift. It spends one admitted request per call, as a real
 * adapter does through {@link GuardedHttp}.
 */
final class FakeProvider {

    static final String ID = "fake";
    static final String API_KEY_ENV = "AETHER_LIVE_FAKE_API_KEY";
    static final String API_KEY = "sk-fake-secret-123";
    static final Map<String, String> CONFIGURED = Map.of(API_KEY_ENV, API_KEY);

    private final List<ChatCompletionRequest> chatRequests = new ArrayList<>();
    private final List<EmbeddingRequest> embeddingRequests = new ArrayList<>();
    private final List<String> batchCalls = new ArrayList<>();
    private int adaptersBuilt;

    private Function<ChatCompletionRequest, ProviderResponse> onInvoke = FakeProvider::healthyCompletion;
    private Flux<ProviderResponse.StreamChunk> stream = Flux.just(
            new ProviderResponse.StreamChunk("s1", 0, "po", false),
            new ProviderResponse.StreamChunk("s1", 0, "ng", true));
    private Function<EmbeddingRequest, EmbeddingOutcome> onEmbed = request -> new EmbeddingOutcome.Success(
            new EmbeddingResponse(request.model(), List.of(new Embedding(0, List.of(0.1f, 0.2f))), 2));
    private boolean batchApi;
    private RuntimeException batchFailure;
    private boolean embeddings = true;
    private String defaultEmbeddingModel = "fake-embed";
    private boolean forcedToolChoice = true;

    static ProviderResponse healthyCompletion(ChatCompletionRequest request) {
        if (LiveChecks.UNKNOWN_MODEL.equals(request.model())) {
            return new ProviderResponse.ProviderError("provider_error", "404 Not Found: the model does not exist", 404, false);
        }
        ChatMessage message = request.tools().isEmpty()
                ? new ChatMessage("assistant", "pong")
                : new ChatMessage("assistant", "", List.of(new ToolCall("call_1", "function", "get_weather", "{\"city\":\"Paris\"}")), null);
        return completion(message, request.tools().isEmpty() ? "stop" : "tool_calls", Usage.of(9, 3));
    }

    static ProviderResponse completion(ChatMessage message, String finishReason, Usage usage) {
        return new ProviderResponse.Completion(new ChatCompletionResponse(
                "id-1", "chat.completion", 0L, "fake-model", List.of(new ChatCompletionChoice(0, message, finishReason)), usage));
    }

    FakeProvider answering(Function<ChatCompletionRequest, ProviderResponse> answer) {
        this.onInvoke = answer;
        return this;
    }

    FakeProvider streaming(List<ProviderResponse.StreamChunk> chunks) {
        this.stream = Flux.fromIterable(chunks);
        return this;
    }

    FakeProvider streamFailingWith(RuntimeException failure) {
        this.stream = Flux.error(failure);
        return this;
    }

    FakeProvider embedding(Function<EmbeddingRequest, EmbeddingOutcome> answer) {
        this.onEmbed = answer;
        return this;
    }

    FakeProvider batchFailingWith(RuntimeException failure) {
        this.batchFailure = failure;
        return this;
    }

    FakeProvider withBatchApi() {
        this.batchApi = true;
        return this;
    }

    FakeProvider withoutEmbeddings() {
        this.embeddings = false;
        return this;
    }

    FakeProvider withoutForcedToolChoice() {
        this.forcedToolChoice = false;
        return this;
    }

    FakeProvider withoutDefaultEmbeddingModel() {
        this.defaultEmbeddingModel = null;
        return this;
    }

    LiveProvider provider() {
        return new LiveProvider(ID, List.of(API_KEY_ENV), List.of(API_KEY_ENV), "fake-model", embeddings, defaultEmbeddingModel, true, forcedToolChoice,
                (env, http) -> {
                    adaptersBuilt++;
                    return adapter(http.guard());
                });
    }

    List<ChatCompletionRequest> chatRequests() {
        return List.copyOf(chatRequests);
    }

    List<EmbeddingRequest> embeddingRequests() {
        return List.copyOf(embeddingRequests);
    }

    List<String> batchCalls() {
        return List.copyOf(batchCalls);
    }

    int adaptersBuilt() {
        return adaptersBuilt;
    }

    private ProviderAdapter adapter(SpendGuard guard) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return "live-" + ID;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                guard.admit();
                chatRequests.add(request);
                return onInvoke.apply(request);
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                guard.admit();
                chatRequests.add(request);
                return JdkFlowAdapter.publisherToFlowPublisher(stream);
            }

            @Override
            public EmbeddingOutcome embed(EmbeddingRequest request) {
                guard.admit();
                embeddingRequests.add(request);
                return onEmbed.apply(request);
            }

            @Override
            public Optional<BatchCapability> batches() {
                return batchApi ? Optional.of(batchCapability(guard)) : Optional.empty();
            }
        };
    }

    private BatchCapability batchCapability(SpendGuard guard) {
        return new BatchCapability() {
            @Override
            public boolean storesInput() {
                return false;
            }

            @Override
            public ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow) {
                guard.admit();
                batchCalls.add("create");
                if (batchFailure != null) {
                    throw batchFailure;
                }
                submission.requests().forEach(line -> chatRequests.add(line.request()));
                return new ProviderBatch("batch_1", "validating", null, BatchCounts.NONE);
            }

            @Override
            public ProviderBatch retrieve(String providerBatchId) {
                guard.admit();
                batchCalls.add("retrieve");
                return new ProviderBatch(providerBatchId, "in_progress", null, BatchCounts.NONE);
            }

            @Override
            public ProviderBatch cancel(String providerBatchId) {
                guard.admit();
                batchCalls.add("cancel");
                return new ProviderBatch(providerBatchId, "cancelling", null, BatchCounts.NONE);
            }

            @Override
            public BatchResults results(String providerOutputFileId) {
                throw new UnsupportedOperationException("the smoke check never waits for results");
            }
        };
    }
}
