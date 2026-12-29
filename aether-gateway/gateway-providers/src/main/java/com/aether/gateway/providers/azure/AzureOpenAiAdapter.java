package com.aether.gateway.providers.azure;

import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.ReportedErrors;
import com.aether.gateway.providers.UpstreamFailures;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ContentNotSupported;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.providers.openai.OpenAiCompatiblePreset;
import com.aether.gateway.providers.openai.OpenAiParameters;
import com.aether.gateway.providers.openai.OpenAiWireMapping;
import com.aether.gateway.providers.openai.wire.WireChatCompletionRequest;
import com.aether.gateway.providers.openai.wire.WireChatCompletionResponse;
import com.aether.gateway.providers.openai.wire.WireEmbeddingRequest;
import com.aether.gateway.providers.openai.wire.WireEmbeddingResponse;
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
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Flow;

/**
 * Azure OpenAI. The request and response bodies are exactly the
 * OpenAI chat-completions and embeddings shapes, so the translation is
 * {@link OpenAiWireMapping}'s, shared with every OpenAI-compatible
 * provider; only the URL (deployment or {@code /openai/v1/}), the
 * {@code api-version} query parameter and the authorisation header differ.
 * Azure's batch API needs its own file and deployment setup and is not
 * offered here.
 */
public class AzureOpenAiAdapter implements ProviderAdapter {

    private static final JsonMapper SNAKE_CASE = OpenAiWireMapping.mapper();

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
        return create(providerName, baseUrl, apiVersion, deployments, auth, apiKey, env, tokenUrlValidator,
                RestClient.builder(), RestClient.builder(), WebClient.builder());
    }

    /** As above, with the HTTP clients to fetch tokens and to call Azure with, so the caller decides their timeouts. */
    public static AzureOpenAiAdapter create(String providerName, String baseUrl, String apiVersion, java.util.Map<String, String> deployments,
                                            AzureAuthSettings auth, String apiKey, java.util.Map<String, String> env,
                                            java.util.function.Consumer<String> tokenUrlValidator,
                                            RestClient.Builder tokenRestBuilder, RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
        return new AzureOpenAiAdapter(new AzureOpenAiSettings(providerName, baseUrl, apiVersion, deployments),
                AzureCredentials.resolve(auth, apiKey, env, tokenUrlValidator, java.time.Clock.systemUTC(), tokenRestBuilder),
                restBuilder, webBuilder);
    }

    @Override
    public String providerName() {
        return settings.providerName();
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return OpenAiParameters.AZURE_OPENAI.ignoredIn(request);
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        Optional<String> refused = OpenAiCompatiblePreset.GENERIC.refusal(request);
        if (refused.isPresent()) {
            return ContentNotSupported.asProviderError(providerName(), refused.get());
        }
        String deployment = settings.deploymentFor(request.model());
        WireChatCompletionRequest wireRequest = wireRequest(request, false, deployment);
        try {
            HttpHeaders auth = authorization();
            WireChatCompletionResponse wireResponse = UpstreamFailures.requireBody(restClient.post()
                    .uri(uri(deployment, "chat/completions"))
                    .headers(headers -> headers.addAll(auth))
                    .body(wireRequest)
                    .retrieve()
                    .body(WireChatCompletionResponse.class));
            return OpenAiWireMapping.completion(wireResponse);
        } catch (CancellationException givenUpOn) {
            throw givenUpOn;
        } catch (AuthorizationFailure e) {
            return e.asUpstreamFailure().asProviderError();
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asProviderError();
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        Optional<String> refused = OpenAiCompatiblePreset.GENERIC.refusal(request);
        if (refused.isPresent()) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(ContentNotSupported.asStreamError(providerName(), refused.get())));
        }
        String deployment = settings.deploymentFor(request.model());
        WireChatCompletionRequest wireRequest = wireRequest(request, true, deployment);
        Flux<ServerSentEvent<String>> events = Mono.fromCallable(this::authorization)
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(auth -> webClient.post()
                        .uri(uri(deployment, "chat/completions"))
                        .headers(headers -> headers.addAll(auth))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .bodyValue(wireRequest)
                        .retrieve()
                        .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                        }));
        String responseId = providerName() + "-" + System.nanoTime();
        Flux<ProviderResponse.StreamChunk> chunks = OpenAiWireMapping.streamChunks(events, responseId);
        return StreamFailures.publish(chunks.onErrorMap(AuthorizationFailure.class, auth -> auth.asUpstreamFailure().asStreamException()));
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        String deployment = settings.deploymentFor(request.model());
        var wireRequest = new WireEmbeddingRequest(deployment, request.inputs(), "float", request.dimensions());
        try {
            HttpHeaders auth = authorization();
            WireEmbeddingResponse wire = UpstreamFailures.requireBody(restClient.post()
                    .uri(uri(deployment, "embeddings"))
                    .headers(headers -> headers.addAll(auth))
                    .body(wireRequest)
                    .retrieve()
                    .body(WireEmbeddingResponse.class));
            ReportedErrors.requireNone(wire.error());
            return UpstreamFailures.embeddings(toDomainEmbeddings(request, wire));
        } catch (CancellationException givenUpOn) {
            throw givenUpOn;
        } catch (AuthorizationFailure e) {
            return e.asUpstreamFailure().asEmbeddingFailure();
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asEmbeddingFailure();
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
        } catch (CancellationException givenUpOn) {
            throw givenUpOn;
        } catch (RuntimeException e) {
            throw new AuthorizationFailure(providerName(), e);
        }
        return headers;
    }

    private static WireChatCompletionRequest wireRequest(ChatCompletionRequest request, boolean stream, String deployment) {
        return OpenAiWireMapping.toWireRequest(request, stream, OpenAiParameters.AZURE_OPENAI).withModel(deployment);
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

        AuthorizationFailure(String providerName, RuntimeException cause) {
            super("Could not authorise the request to '" + providerName + "': " + cause.getMessage(), cause);
        }

        /** An identity provider that refused the client is one thing, and one that could not be asked another. */
        UpstreamFailure asUpstreamFailure() {
            return switch (getCause()) {
                case HttpStatusCodeException answered when !FailureClassifier.isRetryable(answered.getStatusCode().value()) ->
                        UpstreamFailure.credentialsRefused(401);
                case RestClientException unavailable -> UpstreamFailure.of(502, "provider_auth_unavailable", getMessage());
                default -> UpstreamFailure.of(502, UpstreamFailure.AUTH_FAILED, getMessage());
            };
        }
    }
}
