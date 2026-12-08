package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.proxy.web.ChatCompletionController;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.UUID;

@RestController
public class AnthropicMessagesController {

    private final ChatCompletionController chatCompletionController;
    private final ApiKeyLookupPort apiKeyLookupPort;
    private final boolean allowAnonymous;

    public AnthropicMessagesController(
            ChatCompletionController chatCompletionController,
            ApiKeyLookupPort apiKeyLookupPort,
            @Value("${aether.security.allow-anonymous:false}") boolean allowAnonymous) {
        this.chatCompletionController = chatCompletionController;
        this.apiKeyLookupPort = apiKeyLookupPort;
        this.allowAnonymous = allowAnonymous;
    }

    @PostMapping("/v1/messages")
    public Mono<ResponseEntity<Object>> messages(
            @RequestHeader(value = "x-api-key", required = false) String apiKey,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Aether-No-Cache", required = false) String noCacheHeader,
            @RequestHeader(value = "X-Aether-Cache-Threshold", required = false) String thresholdHeader,
            @RequestHeader(value = "X-Aether-Session-Id", required = false) String sessionIdHeader,
            @RequestHeader(value = "X-Aether-Tier", required = false) String tierHeader,
            @RequestBody JsonNode body,
            ServerHttpRequest httpRequest) {
        ChatCompletionRequestDto request = AnthropicRequestTranslation.toChatRequest(body);
        return chatCompletionController
                .complete(bearer(apiKey, authorization), noCacheHeader, thresholdHeader, null, sessionIdHeader, tierHeader, request, httpRequest)
                .map(response -> toAnthropic(response, request.model()));
    }

    @PostMapping("/v1/messages/count_tokens")
    public ResponseEntity<Object> countTokens(
            @RequestHeader(value = "x-api-key", required = false) String apiKey,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody JsonNode body) {
        if (!allowAnonymous && !isKnownKey(bearer(apiKey, authorization))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(AnthropicErrorDto.of("authentication_error", "A valid API key is required."));
        }
        int inputTokens = AnthropicRequestTranslation.toChatRequest(body).messages().stream()
                .mapToInt(AnthropicMessagesController::estimatedTokens)
                .sum();
        return ResponseEntity.ok(Map.of("input_tokens", inputTokens));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<AnthropicErrorDto> unreadableRequest(ServerWebInputException e) {
        return ResponseEntity.badRequest()
                .body(AnthropicErrorDto.of("invalid_request_error", "The request body is not valid JSON or is missing."));
    }

    private static int estimatedTokens(ChatMessageDto message) {
        return Math.max(1, message.content() == null ? 0 : message.content().length() / 4);
    }

    private boolean isKnownKey(String authorization) {
        return authorization != null
                && apiKeyLookupPort.findByRawKey(authorization.substring("Bearer ".length())).isPresent();
    }

    private static String bearer(String apiKey, String authorization) {
        if (apiKey != null && !apiKey.isBlank()) {
            return "Bearer " + apiKey;
        }
        return authorization;
    }

    private static ResponseEntity<Object> toAnthropic(ResponseEntity<Object> response, String model) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders());
        return switch (response.getBody()) {
            case ChatCompletionResponseDto completion -> builder.body(AnthropicResponseTranslation.toMessage(completion));
            case ErrorEnvelopeDto error -> builder.contentType(MediaType.APPLICATION_JSON).body(AnthropicResponseTranslation.toError(error));
            case Flux<?> events -> builder.body(anthropicEvents(events, model));
            case null, default -> response;
        };
    }

    private static Flux<ServerSentEvent<String>> anthropicEvents(Flux<?> openAiEvents, String model) {
        AnthropicStreamTranslation.Step start = AnthropicStreamTranslation.start("msg_" + UUID.randomUUID(), model);
        return openAiEvents.ofType(ServerSentEvent.class)
                .map(event -> String.valueOf(event.data()))
                .scan(start, (step, data) -> AnthropicStreamTranslation.next(step.state(), data))
                .flatMapIterable(AnthropicStreamTranslation.Step::events)
                .map(event -> ServerSentEvent.builder(event.data().toString()).event(event.event()).build());
    }
}
