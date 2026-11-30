package com.aether.gateway.providers.anthropic;

import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicContentBlock;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicMessage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicRequest;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicStreamEvent;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicUsage;
import com.aether.gateway.providers.anthropic.wire.WireThinking;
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
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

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
        var mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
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
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        try {
            WireAnthropicResponse wireResponse = restClient.post()
                    .uri("/messages")
                    .body(toWireRequest(request, false))
                    .retrieve()
                    .body(WireAnthropicResponse.class);
            return new ProviderResponse.Completion(toDomainResponse(wireResponse));
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            return new ProviderResponse.ProviderError("provider_error", e.getMessage(), status, isRetryable(status));
        } catch (RestClientException e) {
            return new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true);
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        String responseId = providerName + "-" + System.nanoTime();
        AtomicInteger index = new AtomicInteger(0);
        Map<Integer, Integer> toolOrdinalByBlockIndex = new ConcurrentHashMap<>();
        AtomicReference<String> stopReason = new AtomicReference<>();
        AtomicReference<WireAnthropicUsage> usage = new AtomicReference<>(WireAnthropicUsage.NONE);

        Flux<ProviderResponse.StreamChunk> flux = webClient.post()
                .uri("/messages")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(toWireRequest(request, true))
                .retrieve()
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                })
                .map(sse -> streamMapper.readValue(sse.data(), WireAnthropicStreamEvent.class))
                // message_start, ping, content_block_stop, message_delta
                // and a text block's content_block_start carry nothing to
                // relay and do not terminate the stream; forwarding them
                // would pad it with empty chunks every client then has to
                // filter out. message_start's input token count and
                // message_delta's stop reason and output token count are
                // held until message_stop, which is the chunk that reports
                // them.
                .mapNotNull(event -> switch (event.type()) {
                    case "message_start" -> {
                        if (event.message() != null && event.message().usage() != null) {
                            usage.updateAndGet(u -> u.overlaidWith(event.message().usage()));
                        }
                        yield null;
                    }
                    case "content_block_start" -> redactedThinkingStart(event)
                            .map(block -> ProviderResponse.StreamChunk.thinking(responseId, index.getAndIncrement(), block))
                            .or(() -> toolUseStart(event, toolOrdinalByBlockIndex)
                                    .map(delta -> new ProviderResponse.StreamChunk(responseId, index.getAndIncrement(), "", false, List.of(delta), null)))
                            .orElse(null);
                    case "content_block_delta" -> contentDelta(event, toolOrdinalByBlockIndex, responseId, index.getAndIncrement());
                    case "message_delta" -> {
                        if (event.delta() != null && event.delta().stopReason() != null) {
                            stopReason.set(event.delta().stopReason());
                        }
                        if (event.usage() != null) {
                            usage.updateAndGet(u -> u.overlaidWith(event.usage()));
                        }
                        yield null;
                    }
                    case "message_stop" -> new ProviderResponse.StreamChunk(
                            responseId, index.getAndIncrement(), "", true, List.of(), mapStopReason(stopReason.get()),
                            usage.get().isEmpty() ? null : usage.get().toUsage());
                    default -> null;
                });

        return JdkFlowAdapter.publisherToFlowPublisher(flux.onErrorMap(StreamFailures::translate));
    }

    private static Optional<ThinkingBlock> redactedThinkingStart(WireAnthropicStreamEvent event) {
        WireAnthropicContentBlock block = event.contentBlock();
        if (block == null || !"redacted_thinking".equals(block.type())) {
            return Optional.empty();
        }
        return Optional.of(ThinkingBlock.redacted(block.data()));
    }

    /** Tool calls are numbered among tool_use blocks only, as OpenAI clients expect, not by Anthropic's block index. */
    private Optional<ToolCallDelta> toolUseStart(WireAnthropicStreamEvent event, Map<Integer, Integer> toolOrdinalByBlockIndex) {
        WireAnthropicContentBlock block = event.contentBlock();
        if (block == null || !"tool_use".equals(block.type())) {
            return Optional.empty();
        }
        int ordinal = toolOrdinalByBlockIndex.size();
        toolOrdinalByBlockIndex.put(event.index(), ordinal);
        return Optional.of(new ToolCallDelta(ordinal, block.id(), block.name(), ""));
    }

    private ProviderResponse.StreamChunk contentDelta(
            WireAnthropicStreamEvent event, Map<Integer, Integer> toolOrdinalByBlockIndex, String responseId, int chunkIndex) {
        var delta = event.delta();
        if (delta != null && (delta.thinking() != null || delta.signature() != null)) {
            return ProviderResponse.StreamChunk.thinking(responseId, chunkIndex, ThinkingBlock.thinking(delta.thinking(), delta.signature()));
        }
        if (delta != null && delta.partialJson() != null && toolOrdinalByBlockIndex.containsKey(event.index())) {
            var fragment = new ToolCallDelta(toolOrdinalByBlockIndex.get(event.index()), null, null, delta.partialJson());
            return new ProviderResponse.StreamChunk(responseId, chunkIndex, "", false, List.of(fragment), null);
        }
        String text = delta != null && delta.text() != null ? delta.text() : "";
        return new ProviderResponse.StreamChunk(responseId, chunkIndex, text, false);
    }

    /**
     * 429 and 529 (Anthropic's own "overloaded") are explicit try-again
     * signals, and 5xx is worth another provider in the chain. Anything
     * else - a bad key, a malformed request, an unknown model - fails
     * identically on every retry, so retrying only spends the request's
     * timeout budget and delays the real error reaching the client.
     */
    private boolean isRetryable(int status) {
        return status == 429 || status == 529 || (status >= 500 && status < 600);
    }

    private WireAnthropicRequest toWireRequest(ChatCompletionRequest request, boolean stream) {
        List<WireAnthropicMessage> messages = AnthropicRequestTranslation.messages(request.messages());

        return new WireAnthropicRequest(
                request.model(),
                messages,
                request.thinking() == null ? defaultMaxTokens : defaultMaxTokens + request.thinking().budgetTokens(),
                AnthropicRequestTranslation.system(request.messages(), autoCacheSystemMinChars),
                stream,
                AnthropicRequestTranslation.tools(request.tools()),
                AnthropicRequestTranslation.toolChoice(request.toolChoice()),
                request.thinking() == null ? null : WireThinking.enabled(request.thinking().budgetTokens()));
    }

    private ChatCompletionResponse toDomainResponse(WireAnthropicResponse wire) {
        String text = wire.content() == null ? "" : wire.content().stream()
                .filter(block -> "text".equals(block.type()))
                .map(WireAnthropicContentBlock::text)
                .collect(Collectors.joining());

        List<ToolCall> toolCalls = wire.content() == null ? List.of() : wire.content().stream()
                .filter(block -> "tool_use".equals(block.type()))
                .map(block -> new ToolCall(block.id(), "function", block.name(), block.input() == null ? "{}" : block.input().toString()))
                .toList();

        List<ThinkingBlock> thinking = wire.content() == null ? List.of() : wire.content().stream()
                .flatMap(block -> toThinkingBlock(block).stream())
                .toList();

        var choice = new ChatCompletionChoice(
                0, new ChatMessage("assistant", text, toolCalls, null, null, thinking), mapStopReason(wire.stopReason()));
        Usage usage = (wire.usage() == null ? WireAnthropicUsage.NONE : wire.usage()).toUsage();

        return new ChatCompletionResponse(
                wire.id(), "chat.completion", System.currentTimeMillis() / 1000,
                wire.model(), List.of(choice), usage);
    }

    private static Optional<ThinkingBlock> toThinkingBlock(WireAnthropicContentBlock block) {
        return switch (block.type()) {
            case "thinking" -> Optional.of(ThinkingBlock.thinking(block.thinking(), block.signature()));
            case "redacted_thinking" -> Optional.of(ThinkingBlock.redacted(block.data()));
            default -> Optional.empty();
        };
    }

    /** Anthropic's stop_reason vocabulary differs from the OpenAI-style one the domain model carries. */
    private String mapStopReason(String stopReason) {
        if (stopReason == null) {
            return null;
        }
        return switch (stopReason) {
            case "max_tokens" -> "length";
            case "tool_use" -> "tool_calls";
            default -> "stop";
        };
    }
}
