package com.aether.gateway.providers.gemini;

import com.aether.gateway.providers.AttachmentSupport;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.gemini.wire.WireGeminiBatchEmbedRequest;
import com.aether.gateway.providers.gemini.wire.WireGeminiBatchEmbedResponse;
import com.aether.gateway.providers.gemini.wire.WireGeminiEmbedContent;
import com.aether.gateway.providers.gemini.wire.WireGeminiEmbedContentRequest;
import com.aether.gateway.providers.gemini.wire.WireGeminiPart;
import com.aether.gateway.providers.gemini.wire.WireGeminiRequest;
import com.aether.gateway.providers.gemini.wire.WireGeminiResponse;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.Flow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.util.stream.IntStream;

/**
 * F2.2 (Phase 12/M9): Google Gemini. A third, genuinely distinct wire
 * shape from the other two adapters: requests are {@code contents}/
 * {@code parts} rather than a flat {@code messages} array, the
 * assistant role is spelled {@code "model"} rather than
 * {@code "assistant"}, a system message is its own top-level
 * {@code systemInstruction} field rather than a message in the array,
 * and the API key is a {@code ?key=} query parameter, not a bearer
 * header. Streaming uses real SSE ({@code ?alt=sse}) but with no
 * {@code [DONE]} sentinel - the stream just ends; "last" is signalled
 * by the final candidate carrying a non-null {@code finishReason}.
 *
 * <p>The request, response and stream translation lives in
 * {@link GeminiMessages}, shared with the Vertex adapter's Google
 * publisher.
 */
public class GeminiAdapter implements ProviderAdapter {

    private static final AttachmentSupport ATTACHMENTS = AttachmentSupport.ALL;

    private final String providerName;
    private final String apiKey;
    private final RestClient restClient;
    private final WebClient webClient;
    private final GeminiBatchClient batches;

    public GeminiAdapter(
            String providerName, String baseUrl, String apiKey, RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
        this.providerName = providerName;
        this.apiKey = apiKey;
        this.restClient = restBuilder
                .baseUrl(baseUrl)
                .messageConverters(converters -> {
                    converters.removeIf(c -> c instanceof JacksonJsonHttpMessageConverter);
                    converters.add(new JacksonJsonHttpMessageConverter(GeminiMessages.mapper()));
                })
                .build();
        this.webClient = webBuilder.baseUrl(baseUrl).build();
        this.batches = new GeminiBatchClient(providerName, baseUrl, apiKey, RestClient.builder());
    }

    /** Issue #26: the Gemini API's batch mode. */
    @Override
    public java.util.Optional<com.aether.gateway.core.port.BatchCapability> batches() {
        return java.util.Optional.of(batches);
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        java.util.Optional<ProviderResponse.ProviderError> refusedContent = ATTACHMENTS.refusalError(providerName(), request);
        if (refusedContent.isPresent()) {
            return refusedContent.get();
        }
        WireGeminiRequest wireRequest;
        try {
            wireRequest = GeminiMessages.toWireRequest(request);
        } catch (ProviderStreamException e) {
            return new ProviderResponse.ProviderError(e.errorCode(), e.getMessage(), e.httpStatus(), e.retryable());
        }
        try {
            WireGeminiResponse wireResponse = restClient.post()
                    .uri(uriBuilder -> uriBuilder
                            .path("/v1beta/models/{model}:generateContent")
                            .queryParamIfPresent("key", java.util.Optional.ofNullable(apiKey))
                            .build(request.model()))
                    .body(wireRequest)
                    .retrieve()
                    .body(WireGeminiResponse.class);
            return new ProviderResponse.Completion(GeminiMessages.toDomainResponse(providerName, request.model(), wireResponse));
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            return new ProviderResponse.ProviderError("provider_error", e.getMessage(), status, GeminiMessages.isRetryable(status));
        } catch (RestClientException e) {
            return new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true);
        }
    }

    /** Wraps the full generateContent request so system instructions and tools are counted too, not just contents. */
    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        try {
            ObjectNode generateContentRequest = GeminiMessages.mapper().valueToTree(GeminiMessages.toWireRequest(request));
            generateContentRequest.put("model", "models/" + request.model());
            ObjectNode body = GeminiMessages.mapper().createObjectNode().set("generateContentRequest", generateContentRequest);
            JsonNode response = restClient.post()
                    .uri(uriBuilder -> uriBuilder
                            .path("/v1beta/models/{model}:countTokens")
                            .queryParamIfPresent("key", java.util.Optional.ofNullable(apiKey))
                            .build(request.model()))
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            return GeminiMessages.totalTokens(response);
        } catch (RuntimeException e) {
            return OptionalInt.empty();
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        java.util.Optional<com.aether.gateway.core.domain.ProviderStreamException> refusedStream =
                ATTACHMENTS.refusalStreamError(providerName(), request);
        if (refusedStream.isPresent()) {
            return reactor.adapter.JdkFlowAdapter.publisherToFlowPublisher(reactor.core.publisher.Flux.error(refusedStream.get()));
        }
        WireGeminiRequest wireRequest;
        try {
            wireRequest = GeminiMessages.toWireRequest(request);
        } catch (ProviderStreamException e) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(e));
        }
        Flux<WireGeminiResponse> responses = webClient.post()
                .uri(uriBuilder -> uriBuilder
                        .path("/v1beta/models/{model}:streamGenerateContent")
                        .queryParam("alt", "sse")
                        .queryParamIfPresent("key", java.util.Optional.ofNullable(apiKey))
                        .build(request.model()))
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(wireRequest)
                .retrieve()
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                })
                .map(sse -> GeminiMessages.mapper().readValue(sse.data(), WireGeminiResponse.class));
        var chunks = GeminiMessages.chunks(responses, providerName + "-" + System.nanoTime());
        return JdkFlowAdapter.publisherToFlowPublisher(chunks.onErrorMap(StreamFailures::translate));
    }

    /**
     * Always {@code batchEmbedContents}, even for one input, so there is a
     * single code path. Gemini's embedding responses carry no token
     * counts, so usage is the gateway's own estimate.
     */
    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        String qualifiedModel = "models/" + request.model();
        var wireRequest = new WireGeminiBatchEmbedRequest(request.inputs().stream()
                .map(text -> new WireGeminiEmbedContentRequest(
                        qualifiedModel, new WireGeminiEmbedContent(List.of(new WireGeminiPart(text))), request.dimensions()))
                .toList());
        try {
            WireGeminiBatchEmbedResponse wireResponse = restClient.post()
                    .uri(uriBuilder -> uriBuilder
                            .path("/v1beta/models/{model}:batchEmbedContents")
                            .queryParamIfPresent("key", java.util.Optional.ofNullable(apiKey))
                            .build(request.model()))
                    .body(wireRequest)
                    .retrieve()
                    .body(WireGeminiBatchEmbedResponse.class);
            List<Embedding> data = IntStream.range(0, wireResponse.embeddings().size())
                    .mapToObj(i -> new Embedding(i, wireResponse.embeddings().get(i).values()))
                    .toList();
            return new EmbeddingOutcome.Success(new EmbeddingResponse(request.model(), data, request.estimatedPromptTokens()));
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError(
                    "provider_error", e.getMessage(), status, GeminiMessages.isRetryable(status)));
        } catch (RestClientException e) {
            return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true));
        }
    }
}
