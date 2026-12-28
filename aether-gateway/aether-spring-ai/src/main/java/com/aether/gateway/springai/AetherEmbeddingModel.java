package com.aether.gateway.springai;

import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.port.EmbeddingUseCase;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.ai.embedding.observation.DefaultEmbeddingModelObservationConvention;
import org.springframework.ai.embedding.observation.EmbeddingModelObservationContext;
import org.springframework.ai.embedding.observation.EmbeddingModelObservationConvention;
import org.springframework.ai.embedding.observation.EmbeddingModelObservationDocumentation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Spring AI's {@link EmbeddingModel} on Aether's routing. The model name
 * is an Aether route; a provider on it that has no embeddings API is
 * skipped, and the others are tried in order with the same retries and
 * circuit breakers as chat.
 */
public final class AetherEmbeddingModel implements EmbeddingModel {

    private static final int NOT_MEASURED = -1;
    private static final EmbeddingModelObservationConvention OBSERVATION_CONVENTION = new DefaultEmbeddingModelObservationConvention();

    private final EmbeddingUseCase embeddings;
    private final EmbeddingOptions defaultOptions;
    private final ObservationRegistry observationRegistry;
    private final AtomicInteger measuredDimensions = new AtomicInteger(NOT_MEASURED);

    private AetherEmbeddingModel(Builder builder) {
        this.embeddings = Objects.requireNonNull(builder.embeddings, "embedding use case");
        this.defaultOptions = builder.defaultOptions;
        this.observationRegistry = builder.observationRegistry;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        com.aether.gateway.core.domain.EmbeddingRequest routed = routed(request);
        EmbeddingModelObservationContext observed = EmbeddingModelObservationContext.builder()
                .embeddingRequest(new EmbeddingRequest(request.getInstructions(),
                        EmbeddingOptions.builder().model(routed.model()).dimensions(routed.dimensions()).build()))
                .provider(AetherChatModel.OBSERVED_SYSTEM)
                .build();
        return EmbeddingModelObservationDocumentation.EMBEDDING_MODEL_OPERATION
                .observation(null, OBSERVATION_CONVENTION, () -> observed, observationRegistry)
                .observe(() -> {
                    EmbeddingResponse response = embed(routed);
                    observed.setResponse(response);
                    return response;
                });
    }

    @Override
    public float[] embed(Document document) {
        return embed(getEmbeddingContent(document));
    }

    /** The configured dimensions when there are any; otherwise the size of one embedding, measured with a single call and remembered. */
    @Override
    public int dimensions() {
        if (defaultOptions.getDimensions() != null) {
            return defaultOptions.getDimensions();
        }
        return measuredDimensions.updateAndGet(known -> known == NOT_MEASURED ? EmbeddingModel.super.dimensions() : known);
    }

    private EmbeddingResponse embed(com.aether.gateway.core.domain.EmbeddingRequest routed) {
        return switch (embeddings.embed(routed)) {
            case EmbeddingOutcome.Success success -> response(success);
            case EmbeddingOutcome.Failure failure -> throw Failures.from(failure.error());
        };
    }

    private com.aether.gateway.core.domain.EmbeddingRequest routed(EmbeddingRequest request) {
        EmbeddingOptions given = request.getOptions();
        String model = given != null && given.getModel() != null ? given.getModel() : defaultOptions.getModel();
        Integer dimensions = given != null && given.getDimensions() != null ? given.getDimensions() : defaultOptions.getDimensions();
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException(
                    "No model to route to: name an Aether route in the request's options, or set aether.spring-ai.embedding.options.model");
        }
        return new com.aether.gateway.core.domain.EmbeddingRequest(model, request.getInstructions(), dimensions);
    }

    private static EmbeddingResponse response(EmbeddingOutcome.Success success) {
        List<Embedding> vectors = success.response().data().stream()
                .map(embedding -> new Embedding(floats(embedding.vector()), embedding.index()))
                .toList();
        int promptTokens = success.response().promptTokens();
        Map<String, Object> routing = success.servedByProvider() == null ? Map.of() : routingOf(success);
        return new EmbeddingResponse(vectors, new EmbeddingResponseMetadata(
                success.response().model() == null ? "" : success.response().model(),
                new DefaultUsage(promptTokens, 0, promptTokens),
                routing));
    }

    private static Map<String, Object> routingOf(EmbeddingOutcome.Success success) {
        Map<String, Object> routing = new HashMap<>(Map.of(
                AetherMetadata.PROVIDER, success.servedByProvider(),
                AetherMetadata.ATTEMPTS, success.upstreamAttempts(),
                AetherMetadata.FAILOVER_CHAIN, success.failoverChain()));
        Optional.ofNullable(success.servedModel()).ifPresent(model -> routing.put(AetherMetadata.MODEL, model));
        return Map.copyOf(routing);
    }

    private static float[] floats(List<Float> vector) {
        float[] values = new float[vector.size()];
        for (int index = 0; index < values.length; index++) {
            values[index] = vector.get(index);
        }
        return values;
    }

    public static final class Builder {

        private EmbeddingUseCase embeddings;
        private EmbeddingOptions defaultOptions = EmbeddingOptions.builder().build();
        private ObservationRegistry observationRegistry = ObservationRegistry.NOOP;

        private Builder() {
        }

        /** The use case embeddings go through: the starter's bean, or the TestKit's gateway. */
        public Builder embeddings(EmbeddingUseCase embeddings) {
            this.embeddings = embeddings;
            return this;
        }

        /** The model (an Aether route) and dimensions of a request that does not name its own. */
        public Builder defaultOptions(EmbeddingOptions defaultOptions) {
            this.defaultOptions = Objects.requireNonNull(defaultOptions, "default options");
            return this;
        }

        /** Where Spring AI's {@code gen_ai.client.operation} observation of each call is recorded; none by default. */
        public Builder observationRegistry(ObservationRegistry observationRegistry) {
            this.observationRegistry = Objects.requireNonNull(observationRegistry, "observation registry");
            return this;
        }

        public AetherEmbeddingModel build() {
            return new AetherEmbeddingModel(this);
        }
    }
}
