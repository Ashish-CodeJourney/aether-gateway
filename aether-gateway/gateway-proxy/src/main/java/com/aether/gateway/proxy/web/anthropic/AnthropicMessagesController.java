package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.TokenCountUseCase;
import com.aether.gateway.proxy.web.ChatCompletionDtoMapper;
import com.aether.gateway.proxy.web.ChatCompletionController;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.proxy.web.QuotaHolds;
import com.aether.gateway.proxy.web.RequestFields;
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
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.exc.JsonNodeException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RestController
public class AnthropicMessagesController {

    static final String TOKEN_COUNT_HEADER = "X-Aether-Token-Count";
    private static final String PROVIDER_HEADER = "X-Aether-Provider";

    private final ChatCompletionController chatCompletionController;
    private final ApiKeyLookupPort apiKeyLookupPort;
    private final QuotaHolds quotaHolds;
    private MetricsPort metrics;
    private final TokenCountUseCase tokenCountUseCase;
    private final ChatCompletionDtoMapper mapper;
    private final boolean allowAnonymous;

    public AnthropicMessagesController(
            ChatCompletionController chatCompletionController,
            ApiKeyLookupPort apiKeyLookupPort,
            QuotaPort quotaPort,
            TokenCountUseCase tokenCountUseCase,
            ChatCompletionDtoMapper mapper,
            @Value("${aether.security.allow-anonymous:false}") boolean allowAnonymous) {
        this.chatCompletionController = chatCompletionController;
        this.apiKeyLookupPort = apiKeyLookupPort;
        this.quotaHolds = new QuotaHolds(quotaPort, this::countSettleFailure);
        this.tokenCountUseCase = tokenCountUseCase;
        this.mapper = mapper;
        this.allowAnonymous = allowAnonymous;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMetrics(MetricsPort metrics) {
        this.metrics = metrics;
    }

    private void countSettleFailure(String what) {
        if (metrics != null) {
            metrics.recordQuotaSettleFailure(what);
        }
    }

    /** Runs after the web server has stopped, when every request has ended or been cut. */
    @jakarta.annotation.PreDestroy
    void giveBackWhatIsStillHeld() {
        quotaHolds.close();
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

    /**
     * Asks the route's first healthy provider with a counting API for the
     * real count; otherwise answers with the gateway's rough estimate.
     * {@value #TOKEN_COUNT_HEADER} says which one the caller got. A known
     * key's call counts toward its request rate limit but reserves and
     * reconciles zero tokens, so it never consumes token quota.
     */
    private com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist = com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY;
    private com.aether.gateway.proxy.web.ClientIpResolver clientIpResolver = new com.aether.gateway.proxy.web.ClientIpResolver(java.util.List.of());

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIpAllowlist(com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist) {
        this.ipAllowlist = ipAllowlist;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClientIpResolver(com.aether.gateway.proxy.web.ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/v1/messages/count_tokens")
    public Mono<ResponseEntity<Object>> countTokens(
            @RequestHeader(value = "x-api-key", required = false) String apiKey,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody JsonNode body,
            ServerHttpRequest httpRequest) {
        Optional<ApiKeyContext> key = knownKey(bearer(apiKey, authorization));
        if (!allowAnonymous && key.isEmpty()) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(AnthropicErrorDto.of("authentication_error", "A valid API key is required.")));
        }
        String clientIp = clientIpResolver.resolve(httpRequest);
        if (key.isPresent() && !ipAllowlist.find(key.get().keyId()).permits(clientIp)) {
            return Mono.just(ResponseEntity.status(HttpStatus.FORBIDDEN).body(AnthropicErrorDto.of(
                    "permission_error", "ip_not_allowed: this API key may not be used from address " + clientIp)));
        }
        ChatCompletionRequestDto request = AnthropicRequestTranslation.toChatRequest(body);
        return Mono.fromCallable(() -> countWithinRateLimit(key, request)).subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(IllegalArgumentException.class, e -> Mono.just(
                        ResponseEntity.badRequest().body(AnthropicErrorDto.of("invalid_request_error", e.getMessage()))));
    }

    private ResponseEntity<Object> countWithinRateLimit(Optional<ApiKeyContext> key, ChatCompletionRequestDto request) {
        if (key.isEmpty()) {
            return count(null, request);
        }
        QuotaHolds.Hold hold = quotaHolds.open();
        try {
            if (hold.reserve(key.get(), UUID.randomUUID().toString(), 0, QuotaHolds.CustomerCharge.NONE)
                    instanceof QuotaHolds.Outcome.Rejected refused) {
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .body(AnthropicErrorDto.of("rate_limit_error", "Request rejected by quota: " + refused.rejected().reason()));
            }
            return count(key.get().keyId(), request);
        } finally {
            hold.release();
        }
    }

    private ResponseEntity<Object> count(String keyId, ChatCompletionRequestDto request) {
        return tokenCountUseCase.countInputTokens(mapper.toDomain(request)
                        .withAttribution(com.aether.gateway.core.domain.RequestAttribution.NONE.forApiKey(keyId)))
                .map(counted -> ResponseEntity.ok()
                        .header(TOKEN_COUNT_HEADER, "provider")
                        .header(PROVIDER_HEADER, counted.provider())
                        .<Object>body(Map.of("input_tokens", counted.inputTokens())))
                .orElseGet(() -> ResponseEntity.ok()
                        .header(TOKEN_COUNT_HEADER, "estimate")
                        .body(Map.of("input_tokens", estimatedTokens(request))));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<AnthropicErrorDto> unreadableRequest(ServerWebInputException e) {
        return ResponseEntity.badRequest()
                .body(AnthropicErrorDto.of("invalid_request_error", "The request body is not valid JSON or is missing."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<AnthropicErrorDto> malformedRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(AnthropicErrorDto.of("invalid_request_error", e.getMessage()));
    }

    @ExceptionHandler(JsonNodeException.class)
    public ResponseEntity<AnthropicErrorDto> valueOfTheWrongType(JsonNodeException e) {
        return ResponseEntity.badRequest().body(AnthropicErrorDto.of("invalid_request_error", RequestFields.WRONG_TYPE));
    }

    private static int estimatedTokens(ChatCompletionRequestDto request) {
        return request.messages().stream().mapToInt(AnthropicMessagesController::estimatedTokens).sum();
    }

    private static int estimatedTokens(ChatMessageDto message) {
        return Math.max(1, message.content() == null ? 0 : message.content().length() / 4);
    }

    private Optional<ApiKeyContext> knownKey(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return Optional.empty();
        }
        return apiKeyLookupPort.findByRawKey(authorization.substring("Bearer ".length()));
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
