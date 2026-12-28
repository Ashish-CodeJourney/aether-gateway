package com.aether.gateway.providers.mock;

import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.UpstreamFailures;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.mock.wire.WireEmbeddingRequest;
import com.aether.gateway.providers.mock.wire.WireEmbeddingResponse;
import com.aether.gateway.providers.openai.OpenAiParameters;
import com.aether.gateway.providers.openai.OpenAiWireMapping;
import com.aether.gateway.providers.openai.wire.WireChatCompletionResponse;
import com.aether.gateway.providers.openai.wire.WireStreamChunkResponse;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.providers.openai.OpenAiBatchClient;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Flow;

/**
 * The mock provider's {@link ProviderAdapter}. Multiple instances can be
 * registered (e.g. "mock-primary", "mock-fallback"), each pointed at a
 * different mock-provider process/URL, which lets routing.yaml express a
 * real failover chain without any real provider credentials. Real
 * providers are reached through adapters that conform to the same
 * {@link ProviderAdapter} contract. mock-provider speaks the OpenAI wire
 * shape, so the mapping (tool calling included) is
 * {@link OpenAiWireMapping}, shared with the generic OpenAI-compatible
 * adapter.
 */
public class MockProviderAdapter implements ProviderAdapter {

    private final String providerName;
    private final RestClient restClient;
    private final WebClient webClient;
    private final OpenAiBatchClient batchClient;

    public MockProviderAdapter(String providerName, String baseUrl, RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
        this.providerName = providerName;
        this.batchClient = new OpenAiBatchClient(providerName, baseUrl + "/v1", null, restBuilder.clone());
        var snakeCaseMapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build();
        this.restClient = restBuilder
                .baseUrl(baseUrl)
                .messageConverters(converters -> {
                    converters.removeIf(c -> c instanceof JacksonJsonHttpMessageConverter);
                    converters.add(new JacksonJsonHttpMessageConverter(snakeCaseMapper));
                })
                .build();
        this.webClient = webBuilder
                .baseUrl(baseUrl)
                .codecs(codecs -> codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(snakeCaseMapper)))
                .build();
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public java.util.Optional<BatchCapability> batches() {
        return java.util.Optional.of(batchClient);
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return OpenAiParameters.MOCK.ignoredIn(request);
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        var wireRequest = OpenAiWireMapping.toWireRequest(OpenAiParameters.MOCK.fit(request), false);
        try {
            WireChatCompletionResponse wireResponse = UpstreamFailures.requireBody(restClient.post()
                    .uri("/v1/chat/completions")
                    .body(wireRequest)
                    .retrieve()
                    .body(WireChatCompletionResponse.class));
            return UpstreamFailures.completion(OpenAiWireMapping.toDomainResponse(wireResponse));
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asProviderError();
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        var snakeCaseMapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build();
        String responseId = providerName + "-" + System.nanoTime();

        Flux<WireStreamChunkResponse> wireChunks = webClient.post()
                .uri("/v1/chat/completions")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(OpenAiWireMapping.toWireRequest(OpenAiParameters.MOCK.fit(request), true))
                .retrieve()
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                })
                .takeWhile(sse -> !"[DONE]".equals(sse.data()))
                .map(sse -> snakeCaseMapper.readValue(sse.data(), WireStreamChunkResponse.class));
        Flux<ProviderResponse.StreamChunk> flux = OpenAiWireMapping.toStreamChunks(wireChunks, responseId);

        return StreamFailures.publish(flux);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        var wireRequest = new WireEmbeddingRequest(request.model(), request.inputs(), "float", request.dimensions());
        try {
            WireEmbeddingResponse wireResponse = UpstreamFailures.requireBody(restClient.post()
                    .uri("/v1/embeddings")
                    .body(wireRequest)
                    .retrieve()
                    .body(WireEmbeddingResponse.class));
            return UpstreamFailures.embeddings(toDomainEmbeddings(request, wireResponse));
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asEmbeddingFailure();
        }
    }

    private EmbeddingResponse toDomainEmbeddings(EmbeddingRequest request, WireEmbeddingResponse wire) {
        List<Embedding> data = wire.data().stream()
                .map(d -> new Embedding(d.index(), d.embedding()))
                .toList();
        int promptTokens = wire.usage() != null && wire.usage().promptTokens() != null
                ? wire.usage().promptTokens() : request.estimatedPromptTokens();
        return new EmbeddingResponse(wire.model() != null ? wire.model() : request.model(), data, promptTokens);
    }

}
