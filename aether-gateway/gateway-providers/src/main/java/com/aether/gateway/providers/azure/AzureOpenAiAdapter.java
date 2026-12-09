package com.aether.gateway.providers.azure;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ContentNotSupported;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.providers.openai.OpenAiCompatiblePreset;
import com.aether.gateway.providers.openai.OpenAiWireMapping;
import com.aether.gateway.providers.openai.wire.WireChatCompletionRequest;
import com.aether.gateway.providers.openai.wire.WireChatCompletionResponse;
import com.aether.gateway.providers.openai.wire.WireEmbeddingRequest;
import com.aether.gateway.providers.openai.wire.WireEmbeddingResponse;
import com.aether.gateway.providers.openai.wire.WireStreamChunkResponse;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;

/**
 * Issue #59: Azure OpenAI. The request and response bodies are exactly the
 * OpenAI chat-completions and embeddings shapes, so the translation is
 * {@link OpenAiWireMapping}'s, shared with every OpenAI-compatible
 * provider; only the URL (deployment or {@code /openai/v1/}), the
 * {@code api-version} query parameter and the authorisation header differ.
 * Azure's batch API needs its own file and deployment setup and is not
 * offered here.
 */
public class AzureOpenAiAdapter implements ProviderAdapter {

    private static final JsonMapper SNAKE_CASE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private final AzureOpenAiSettings settings;
    private final AzureCredential credential;
    private final RestClient restClient;
    private final WebClient webClient;

    public AzureOpenAiAdapter(AzureOpenAiSettings settings, AzureCredential credential,
                              RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
        this.settings = settings;
        this.credential = credential;
        this.restClient = restBuilder
                .messageConverters(converters -> {
                    converters.removeIf(c -> c instanceof JacksonJsonHttpMessageConverter);
                    converters.add(new JacksonJsonHttpMessageConverter(SNAKE_CASE));
                })
                .build();
        this.webClient = webBuilder
                .codecs(codecs -> codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(SNAKE_CASE)))
                .build();
    }

    /** Wires an adapter from routing.yaml settings, resolving its credential from {@code env} (see {@link AzureCredentials}). */
    public static AzureOpenAiAdapter create(String providerName, String baseUrl, String apiVersion, java.util.Map<String, String> deployments,
                                            AzureAuthSettings auth, String apiKey, java.util.Map<String, String> env,
                                            java.util.function.Consumer<String> tokenUrlValidator) {
        return new AzureOpenAiAdapter(new AzureOpenAiSettings(providerName, baseUrl, apiVersion, deployments),
                AzureCredentials.resolve(auth, apiKey, env, tokenUrlValidator, java.time.Clock.systemUTC(), RestClient.builder()),
                RestClient.builder(), WebClient.builder());
    }

    @Override
    public String providerName() {
        return settings.providerName();
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        Optional<String> refused = OpenAiCompatiblePreset.GENERIC.refusal(request);
        if (refused.isPresent()) {
            return ContentNotSupported.asProviderError(providerName(), refused.get());
        }
        String deployment = settings.deploymentFor(request.model());
        try {
            HttpHeaders auth = authorization();
            WireChatCompletionResponse wireResponse = restClient.post()
                    .uri(uri(deployment, "chat/completions"))
                    .headers(headers -> headers.addAll(auth))
                    .body(forDeployment(OpenAiWireMapping.toWireRequest(request, false), deployment))
                    .retrieve()
                    .body(WireChatCompletionResponse.class);
            return new ProviderResponse.Completion(OpenAiWireMapping.toDomainResponse(wireResponse));
        } catch (HttpStatusCodeException e) {
            return httpError(e);
        } catch (RestClientException e) {
            return new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true);
        } catch (AuthorizationFailure e) {
            return e.asProviderError();
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        Optional<String> refused = OpenAiCompatiblePreset.GENERIC.refusal(request);
        if (refused.isPresent()) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(ContentNotSupported.asStreamError(providerName(), refused.get())));
        }
        String deployment = settings.deploymentFor(request.model());
        Flux<WireStreamChunkResponse> wireChunks = Flux.defer(() -> {
            HttpHeaders auth = authorization();
            return webClient.post()
                    .uri(uri(deployment, "chat/completions"))
                    .headers(headers -> headers.addAll(auth))
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .bodyValue(forDeployment(OpenAiWireMapping.toWireRequest(request, true), deployment))
                    .retrieve()
                    .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                    })
                    .takeWhile(sse -> !"[DONE]".equals(sse.data()))
                    .map(sse -> SNAKE_CASE.readValue(sse.data(), WireStreamChunkResponse.class));
        });
        String responseId = providerName() + "-" + System.nanoTime();
        Flux<ProviderResponse.StreamChunk> chunks = OpenAiWireMapping.toStreamChunks(wireChunks, responseId);
        return JdkFlowAdapter.publisherToFlowPublisher(chunks.onErrorMap(AzureOpenAiAdapter::translateStreamFailure));
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        String deployment = settings.deploymentFor(request.model());
        var wireRequest = new WireEmbeddingRequest(deployment, request.inputs(), "float", request.dimensions());
        try {
            HttpHeaders auth = authorization();
            WireEmbeddingResponse wire = restClient.post()
                    .uri(uri(deployment, "embeddings"))
                    .headers(headers -> headers.addAll(auth))
                    .body(wireRequest)
                    .retrieve()
                    .body(WireEmbeddingResponse.class);
            return new EmbeddingOutcome.Success(toDomainEmbeddings(request, wire));
        } catch (HttpStatusCodeException e) {
            return new EmbeddingOutcome.Failure(httpError(e));
        } catch (RestClientException e) {
            return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true));
        } catch (AuthorizationFailure e) {
            return new EmbeddingOutcome.Failure(e.asProviderError());
        }
    }

    URI uri(String deployment, String operation) {
        if (settings.usesV1Endpoint()) {
            return URI.create(settings.baseUrl() + "/openai/v1/" + operation);
        }
        return UriComponentsBuilder.fromUriString(settings.baseUrl())
                .path("/openai/deployments/{deployment}/" + operation)
                .queryParam("api-version", "{apiVersion}")
                .encode()
                .buildAndExpand(deployment, settings.apiVersion())
                .toUri();
    }

    private HttpHeaders authorization() {
        HttpHeaders headers = new HttpHeaders();
        try {
            credential.authorize(headers);
        } catch (RuntimeException e) {
            throw new AuthorizationFailure(providerName(), e);
        }
        return headers;
    }

    private static WireChatCompletionRequest forDeployment(WireChatCompletionRequest wire, String deployment) {
        return new WireChatCompletionRequest(deployment, wire.messages(), wire.stream(), wire.tools(), wire.toolChoice(),
                wire.streamOptions(), wire.reasoningEffort(), wire.temperature(), wire.maxTokens(), wire.maxCompletionTokens(),
                wire.stop(), wire.topP(), wire.seed(), wire.responseFormat());
    }

    private static ProviderResponse.ProviderError httpError(HttpStatusCodeException e) {
        int status = e.getStatusCode().value();
        boolean retryable = status == 429 || status == 503 || status == 504;
        return new ProviderResponse.ProviderError("provider_error", e.getMessage(), status, retryable);
    }

    private static Throwable translateStreamFailure(Throwable failure) {
        return failure instanceof AuthorizationFailure auth
                ? new ProviderStreamException(502, AuthorizationFailure.ERROR_CODE, auth.getMessage(), true)
                : StreamFailures.translate(failure);
    }

    private static EmbeddingResponse toDomainEmbeddings(EmbeddingRequest request, WireEmbeddingResponse wire) {
        List<Embedding> data = wire.data().stream()
                .map(d -> new Embedding(d.index(), d.embedding()))
                .toList();
        int promptTokens = wire.usage() != null && wire.usage().promptTokens() != null
                ? wire.usage().promptTokens() : request.estimatedPromptTokens();
        return new EmbeddingResponse(wire.model() != null ? wire.model() : request.model(), data, promptTokens);
    }

    private static final class AuthorizationFailure extends RuntimeException {

        static final String ERROR_CODE = "provider_auth_failed";

        AuthorizationFailure(String providerName, RuntimeException cause) {
            super("Could not authorise the request to '" + providerName + "': " + cause.getMessage(), cause);
        }

        ProviderResponse.ProviderError asProviderError() {
            return new ProviderResponse.ProviderError(ERROR_CODE, getMessage(), 502, true);
        }
    }
}
