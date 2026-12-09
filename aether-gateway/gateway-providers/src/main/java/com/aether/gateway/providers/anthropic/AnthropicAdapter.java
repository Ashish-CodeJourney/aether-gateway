package com.aether.gateway.providers.anthropic;

import com.aether.gateway.providers.AttachmentSupport;
import com.aether.gateway.core.domain.ProviderStreamException;
import java.util.Optional;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicStreamEvent;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import java.util.OptionalInt;
import java.util.concurrent.Flow;
import tools.jackson.databind.JsonNode;

/**
 * Anthropic's Messages API - the fourth distinct wire shape behind the
 * one {@link ProviderAdapter} port, and the least OpenAI-like of them:
 *
 * <ul>
 *   <li>auth is {@code x-api-key} plus a required {@code anthropic-version}
 *       header, not a bearer token;</li>
 *   <li>a system prompt is a top-level {@code system} string, not a
 *       message with {@code role: "system"};</li>
 *   <li>assistant output is a list of typed content blocks, not a
 *       string;</li>
 *   <li>{@code max_tokens} is required. The domain
 *       {@link ChatCompletionRequest} carries no such field, so this
 *       adapter supplies a configured default - see
 *       {@code defaultMaxTokens};</li>
 *   <li>the stream is a sequence of named event types
 *       ({@code message_start}, {@code content_block_delta},
 *       {@code message_stop}, ...) rather than one repeated chunk shape
 *       ended by a {@code [DONE]} sentinel;</li>
 *   <li>tool calling uses {@code tools} with {@code input_schema},
 *       {@code tool_use} and {@code tool_result} content blocks, and
 *       streams a call's input as {@code input_json_delta} fragments -
 *       translated to and from OpenAI's shape here and in
 *       {@link AnthropicRequestTranslation}.</li>
 * </ul>
 *
 * <p><strong>Not verified against the live API.</strong> Every test
 * behind this adapter runs against MockWebServer with fixtures written
 * from Anthropic's published wire format; no request from this code has
 * ever reached api.anthropic.com. Treat it as unproven until someone
 * runs it with a real key. This is stated here rather than left for a
 * user to discover.
 */
public class AnthropicAdapter implements ProviderAdapter {

    private static final AttachmentSupport ATTACHMENTS = AttachmentSupport.ALL;

    /**
     * Pinned rather than tracking "latest": Anthropic's versioning
     * contract is that a pinned version keeps its response shape, so
     * upgrading is a deliberate change with a test run behind it, not
     * something that happens to this gateway overnight.
     */
    private static final String API_VERSION = "2023-06-01";

    private final String providerName;
    private final int defaultMaxTokens;
    private final int autoCacheSystemMinChars;
    private final RestClient restClient;
    private final WebClient webClient;
    private final JsonMapper streamMapper;
    private final AnthropicBatchClient batchClient;

    /**
     * @param defaultMaxTokens sent as {@code max_tokens} on every
     *                         request, since the API rejects a request
     *                         without it and the domain model has
     *                         nowhere to carry a caller-supplied value.
     */
    public AnthropicAdapter(
            String providerName,
            String baseUrl,
            String apiKey,
            int defaultMaxTokens,
            RestClient.Builder restBuilder,
            WebClient.Builder webBuilder) {
        this(providerName, baseUrl, apiKey, defaultMaxTokens, 0, restBuilder, webBuilder);
    }

    public AnthropicAdapter(
            String providerName,
            String baseUrl,
            String apiKey,
            int defaultMaxTokens,
            int autoCacheSystemMinChars,
            RestClient.Builder restBuilder,
            WebClient.Builder webBuilder) {
        if (defaultMaxTokens < 1) {
            throw new IllegalArgumentException("defaultMaxTokens must be at least 1, was " + defaultMaxTokens);
        }
        this.providerName = providerName;
        this.defaultMaxTokens = defaultMaxTokens;
        this.autoCacheSystemMinChars = autoCacheSystemMinChars;
        // Anthropic's wire format is snake_case (max_tokens, stop_reason,
        // input_tokens). Nulls are omitted because the API rejects
        // "system": null outright - absent and null are not the same
        // thing to it.
        var mapper = AnthropicMessages.mapper();
        this.streamMapper = mapper;

        var rest = restBuilder
                .baseUrl(baseUrl)
                .defaultHeader("anthropic-version", API_VERSION)
                .messageConverters(converters -> {
                    converters.removeIf(c -> c instanceof JacksonJsonHttpMessageConverter);
                    converters.add(new JacksonJsonHttpMessageConverter(mapper));
                });
        var web = webBuilder
                .baseUrl(baseUrl)
                .defaultHeader("anthropic-version", API_VERSION)
                .codecs(codecs -> codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(mapper)));
        if (apiKey != null && !apiKey.isBlank()) {
            rest = rest.defaultHeader("x-api-key", apiKey);
            web = web.defaultHeader("x-api-key", apiKey);
        }
        this.restClient = rest.build();
        this.webClient = web.build();
        this.batchClient = new AnthropicBatchClient(providerName, defaultMaxTokens, autoCacheSystemMinChars, this.restClient);
    }

    /** Issue #26: Anthropic's Message Batches API. */
    @Override
    public Optional<com.aether.gateway.core.port.BatchCapability> batches() {
        return Optional.of(batchClient);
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
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return new ProviderResponse.ProviderError(AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), 400, false);
        }
        try {
            WireAnthropicResponse wireResponse = restClient.post()
                    .uri("/messages")
                    .body(AnthropicMessages.toWireRequest(request, defaultMaxTokens, autoCacheSystemMinChars, false))
                    .retrieve()
                    .body(WireAnthropicResponse.class);
            return new ProviderResponse.Completion(AnthropicMessages.toDomainResponse(wireResponse));
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            return new ProviderResponse.ProviderError("provider_error", e.getMessage(), status, AnthropicMessages.isRetryable(status));
        } catch (RestClientException e) {
            return new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true);
        }
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        try {
            JsonNode response = restClient.post()
                    .uri("/messages/count_tokens")
                    .body(AnthropicMessages.toWireRequest(request, defaultMaxTokens, autoCacheSystemMinChars, false).forTokenCount())
                    .retrieve()
                    .body(JsonNode.class);
            return response != null && response.path("input_tokens").isInt()
                    ? OptionalInt.of(response.get("input_tokens").asInt())
                    : OptionalInt.empty();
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
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(new ProviderStreamException(
                    400, AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), false)));
        }
        Flux<WireAnthropicStreamEvent> events = webClient.post()
                .uri("/messages")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(AnthropicMessages.toWireRequest(request, defaultMaxTokens, autoCacheSystemMinChars, true))
                .retrieve()
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                })
                .map(sse -> streamMapper.readValue(sse.data(), WireAnthropicStreamEvent.class));
        Flux<ProviderResponse.StreamChunk> flux = AnthropicStreamTranslation.chunks(events, providerName + "-" + System.nanoTime());
        return JdkFlowAdapter.publisherToFlowPublisher(flux.onErrorMap(StreamFailures::translate));
    }
}
