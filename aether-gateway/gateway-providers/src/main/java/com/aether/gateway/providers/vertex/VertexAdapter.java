package com.aether.gateway.providers.vertex;

import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.providers.UpstreamFailures;
import com.aether.gateway.providers.AttachmentSupport;
import java.net.URI;
import java.util.Optional;
import com.aether.gateway.providers.gemini.GeminiMessages;
import com.aether.gateway.providers.gemini.GeminiParameters;
import com.aether.gateway.providers.gemini.wire.WireGeminiRequest;
import com.aether.gateway.providers.gemini.wire.WireGeminiResponse;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.providers.cloudauth.NoCloudCredentialsException;
import com.aether.gateway.providers.anthropic.AnthropicMessages;
import com.aether.gateway.providers.anthropic.AnthropicStreamTranslation;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicRequest;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicStreamEvent;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Flow;

public class VertexAdapter implements ProviderAdapter {

    private static final AttachmentSupport ATTACHMENTS = AttachmentSupport.INLINE_ONLY;

    private static final String PLATFORM_VERSION = "vertex-2023-10-16";

    private final VertexSettings settings;
    private final AccessTokens tokens;
    private final RestClient restClient;
    private final WebClient webClient;

    public VertexAdapter(VertexSettings settings, AccessTokens tokens, RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
        this.settings = settings;
        this.tokens = tokens;
        this.restClient = restBuilder.build();
        this.webClient = webBuilder.build();
    }

    /** Vertex AI batch prediction, offered only when a Cloud Storage batch bucket is configured. */
    @Override
    public Optional<com.aether.gateway.core.port.BatchCapability> batches() {
        return settings.batchBucket() == null
                ? Optional.empty()
                : Optional.of(new VertexBatchClient(settings, this::accessToken, restClient));
    }

    @Override
    public String providerName() {
        return settings.providerName();
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        ParameterSupport parameters = settings.publisher() == VertexPublisher.GOOGLE
                ? GeminiParameters.VERTEX_AI : AnthropicMessages.parameters();
        return parameters.ignoredIn(request);
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        java.util.Optional<ProviderResponse.ProviderError> refusedContent = ATTACHMENTS.refusalError(providerName(), request);
        if (refusedContent.isPresent()) {
            return refusedContent.get();
        }
        if (settings.publisher() == VertexPublisher.GOOGLE) {
            return invokeGemini(request);
        }
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return new ProviderResponse.ProviderError(AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), 400, false);
        }
        String token;
        try {
            token = accessToken();
        } catch (ProviderStreamException e) {
            return UpstreamFailure.from(e).asProviderError();
        }
        byte[] requestBody = body(request, false);
        try {
            byte[] responseBody = restClient.post()
                    .uri(settings.modelUri(request.model(), "rawPredict"))
                    .headers(headers -> headers.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(byte[].class);
            WireAnthropicResponse wire = AnthropicMessages.mapper().readValue(UpstreamFailures.requireBody(responseBody), WireAnthropicResponse.class);
            return AnthropicMessages.completion(wire);
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asProviderError();
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        java.util.Optional<com.aether.gateway.core.domain.ProviderStreamException> refusedStream =
                ATTACHMENTS.refusalStreamError(providerName(), request);
        if (refusedStream.isPresent()) {
            return reactor.adapter.JdkFlowAdapter.publisherToFlowPublisher(reactor.core.publisher.Flux.error(refusedStream.get()));
        }
        if (settings.publisher() == VertexPublisher.GOOGLE) {
            return streamGemini(request);
        }
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(new ProviderStreamException(
                    400, AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), false)));
        }
        byte[] requestBody = body(request, true);
        Flux<WireAnthropicStreamEvent> events = Mono.fromCallable(this::accessToken)
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(token -> webClient.post()
                        .uri(settings.modelUri(request.model(), "streamRawPredict"))
                        .headers(headers -> headers.setBearerAuth(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .bodyValue(requestBody)
                        .retrieve()
                        .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                        }))
                .map(sse -> AnthropicMessages.mapper().readValue(sse.data(), WireAnthropicStreamEvent.class));
        var chunks = AnthropicStreamTranslation.chunks(events, settings.providerName() + "-" + System.nanoTime());
        return StreamFailures.publish(chunks);
    }

    /** Only the Google publisher is counted for now; Anthropic-on-Vertex falls back to the gateway's estimate. */
    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        if (settings.publisher() != VertexPublisher.GOOGLE) {
            return OptionalInt.empty();
        }
        try {
            byte[] body = GeminiMessages.mapper().writeValueAsBytes(GeminiMessages.toWireRequest(request, GeminiParameters.VERTEX_AI));
            String token = accessToken();
            byte[] responseBody = restClient.post()
                    .uri(settings.modelUri(request.model(), "countTokens"))
                    .headers(headers -> headers.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(byte[].class);
            return GeminiMessages.totalTokens(GeminiMessages.mapper().readTree(responseBody));
        } catch (RuntimeException e) {
            return OptionalInt.empty();
        }
    }

    private ProviderResponse invokeGemini(ChatCompletionRequest request) {
        WireGeminiRequest wireRequest;
        String token;
        try {
            wireRequest = GeminiMessages.toWireRequest(request, GeminiParameters.VERTEX_AI);
            token = accessToken();
        } catch (ProviderStreamException e) {
            return UpstreamFailure.from(e).asProviderError();
        }
        byte[] requestBody = GeminiMessages.mapper().writeValueAsBytes(wireRequest);
        try {
            byte[] responseBody = restClient.post()
                    .uri(settings.modelUri(request.model(), "generateContent"))
                    .headers(headers -> headers.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(byte[].class);
            WireGeminiResponse wire = GeminiMessages.mapper().readValue(UpstreamFailures.requireBody(responseBody), WireGeminiResponse.class);
            return UpstreamFailures.completion(GeminiMessages.toDomainResponse(settings.providerName(), request.model(), wire));
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asProviderError();
        }
    }

    private Flow.Publisher<ProviderResponse.StreamChunk> streamGemini(ChatCompletionRequest request) {
        WireGeminiRequest wireRequest;
        try {
            wireRequest = GeminiMessages.toWireRequest(request, GeminiParameters.VERTEX_AI);
        } catch (ProviderStreamException e) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(e));
        }
        byte[] body = GeminiMessages.mapper().writeValueAsBytes(wireRequest);
        Flux<WireGeminiResponse> responses = Mono.fromCallable(this::accessToken)
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(token -> webClient.post()
                        .uri(URI.create(settings.modelUri(request.model(), "streamGenerateContent") + "?alt=sse"))
                        .headers(headers -> headers.setBearerAuth(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .bodyValue(body)
                        .retrieve()
                        .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                        }))
                .map(sse -> GeminiMessages.mapper().readValue(sse.data(), WireGeminiResponse.class));
        var chunks = GeminiMessages.chunks(responses, settings.providerName() + "-" + System.nanoTime());
        return StreamFailures.publish(chunks);
    }

    private byte[] body(ChatCompletionRequest request, boolean stream) {
        WireAnthropicRequest wire = AnthropicMessages.toWireRequest(request, settings.defaultMaxTokens(), stream)
                .forHostedPlatform(PLATFORM_VERSION, true);
        return AnthropicMessages.mapper().writeValueAsBytes(wire);
    }

    private String accessToken() {
        if (tokens == null) {
            throw UpstreamFailure.of(401, "provider_credentials_missing",
                    "No service account configured for provider '" + settings.providerName() + "'").asStreamException();
        }
        try {
            return tokens.accessToken();
        } catch (CancellationException givenUpOn) {
            throw givenUpOn;
        } catch (HttpStatusCodeException e) {
            boolean unavailable = e.getStatusCode().is5xxServerError() || e.getStatusCode().value() == 429;
            throw (unavailable
                    ? UpstreamFailure.of(502, "provider_auth_unavailable", e.getMessage())
                    : UpstreamFailure.of(401, "provider_auth_failed", e.getMessage())).asStreamException();
        } catch (NoCloudCredentialsException e) {
            throw UpstreamFailure.of(401, "provider_credentials_missing", e.getMessage()).asStreamException();
        } catch (RuntimeException e) {
            throw UpstreamFailure.of(502, "provider_auth_unavailable", e.getMessage()).asStreamException();
        }
    }
}
