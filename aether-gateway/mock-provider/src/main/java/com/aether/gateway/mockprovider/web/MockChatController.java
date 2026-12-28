package com.aether.gateway.mockprovider.web;

import com.aether.gateway.mockprovider.ActiveStreamTracker;
import com.aether.gateway.mockprovider.DefaultControlsHolder;
import com.aether.gateway.mockprovider.FaultInjector;
import com.aether.gateway.mockprovider.MockControls;
import com.aether.gateway.mockprovider.MockFailure;
import com.aether.gateway.mockprovider.MockToolCalling;
import com.aether.gateway.mockprovider.StreamChunkGenerator;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

// Uses Mono<ResponseEntity<Object>> for both the JSON and SSE response
// shapes; see ChatCompletionController's javadoc in gateway-proxy for
// why Mono<ServerResponse> does not work on an annotated controller
// without a RouterFunction bean present.
@RestController
public class MockChatController {

    /** A model whose name contains this is refused as unknown; every other name is answered. */
    static final String UNKNOWN_MODEL_MARKER = "no-such-model";

    private final FaultInjector faultInjector = new FaultInjector(new Random());
    private final StreamChunkGenerator streamChunkGenerator = new StreamChunkGenerator();
    private final DefaultControlsHolder defaultControlsHolder;
    private final ActiveStreamTracker activeStreamTracker;
    private final ObjectMapper jsonMapper = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    public MockChatController(DefaultControlsHolder defaultControlsHolder, ActiveStreamTracker activeStreamTracker) {
        this.defaultControlsHolder = defaultControlsHolder;
        this.activeStreamTracker = activeStreamTracker;
    }

    @PostMapping(value = "/v1/chat/completions")
    public Mono<ResponseEntity<Object>> complete(
            @RequestBody ChatCompletionRequestDto request,
            @RequestHeader HttpHeaders headers) {

        MockControls controls = defaultControlsHolder.resolve(parseControls(headers));
        boolean streaming = Boolean.TRUE.equals(request.stream());

        var failure = faultInjector.determineFailure(controls);
        if (failure.filter(MockFailure::insideTheAnswer).isPresent()) {
            return streaming ? brokenStream(request, controls, failure.get()) : brokenAnswer(request, controls, failure.get());
        }
        if (failure.isPresent()) {
            return failureResponse(failure.get(), controls);
        }

        if (request.model() != null && request.model().contains(UNKNOWN_MODEL_MARKER)) {
            return Mono.just(ResponseEntity.status(404).contentType(MediaType.APPLICATION_JSON).body((Object) modelNotFound(request.model())));
        }

        return streaming ? streamingResponse(request, controls) : nonStreamingResponse(request, controls);
    }

    private static final Map<String, Object> ERROR_UNDER_200 =
            Map.of("code", 503, "type", "server_error", "message", "Injected failure via X-Mock-Fail: stream_error");

    private Mono<ResponseEntity<Object>> brokenAnswer(ChatCompletionRequestDto request, MockControls controls, MockFailure failure) {
        Object body = MockFailure.CONTENT_FILTER.equals(failure.errorCode())
                ? new ChatCompletionResponseDto("mock-" + UUID.randomUUID(), "chat.completion", Instant.now().getEpochSecond(), request.model(),
                        List.of(new ChoiceDto(0, new ChatMessageDto("assistant", ""), MockFailure.CONTENT_FILTER)), usage(request, controls))
                : Map.of("error", ERROR_UNDER_200);
        return applyLatency(Mono.just(ResponseEntity.ok(body)), controls.latencyMs());
    }

    /** {@code truncateAt} says how many chunks go out before the failure; none when it is not set. */
    private Mono<ResponseEntity<Object>> brokenStream(ChatCompletionRequestDto request, MockControls controls, MockFailure failure) {
        String responseId = "mock-" + UUID.randomUUID();
        List<StreamChunkGenerator.Chunk> chunks = streamChunkGenerator.generate(responseId, request.model(), streamedText(request));
        int sent = controls.truncateAt() == null ? 0 : Math.min(controls.truncateAt(), chunks.size() - 1);
        Flux<ServerSentEvent<String>> ending = MockFailure.CONTENT_FILTER.equals(failure.errorCode())
                ? Flux.just(toSseEvent(new StreamChunkGenerator.Chunk(responseId, sent, request.model(), "", MockFailure.CONTENT_FILTER)),
                        ServerSentEvent.<String>builder("[DONE]").build())
                : Flux.just(ServerSentEvent.builder(writeJson(Map.of("id", responseId, "error", ERROR_UNDER_200))).build());
        Flux<ServerSentEvent<String>> events = Flux.fromIterable(chunks.subList(0, sent)).map(this::toSseEvent).concatWith(ending);
        Flux<ServerSentEvent<String>> body = (controls.streamDelayMs() == null ? events : events.delayElements(Duration.ofMillis(controls.streamDelayMs())))
                .doOnSubscribe(s -> activeStreamTracker.streamStarted())
                .doFinally(signal -> activeStreamTracker.streamFinished());
        return applyLatency(Mono.just(ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body((Object) body)), controls.latencyMs());
    }

    /** OpenAI's own body for an unknown model, so a caller's error handling sees the real shape. */
    private static Map<String, Object> modelNotFound(String model) {
        return Map.of("error", Map.of(
                "message", "The model `" + model + "` does not exist",
                "type", "invalid_request_error",
                "code", "model_not_found"));
    }

    private Mono<ResponseEntity<Object>> nonStreamingResponse(ChatCompletionRequestDto request, MockControls controls) {
        Mono<ResponseEntity<Object>> response = Mono.just(
                ResponseEntity.ok((Object) successBody(request, controls)));
        return applyLatency(response, controls.latencyMs());
    }

    private Mono<ResponseEntity<Object>> streamingResponse(ChatCompletionRequestDto request, MockControls controls) {
        String responseId = "mock-" + UUID.randomUUID();
        List<StreamChunkGenerator.Chunk> chunks = MockToolCalling.toolCallFor(request.toolNames(), lastRole(request))
                .map(call -> streamChunkGenerator.generateToolCall(responseId, request.model(), call))
                .orElseGet(() -> streamChunkGenerator.generate(responseId, request.model(), streamedText(request)));

        int limit = controls.truncateAt() != null ? Math.min(controls.truncateAt(), chunks.size()) : chunks.size();
        boolean truncated = controls.truncateAt() != null && controls.truncateAt() < chunks.size();

        Flux<ServerSentEvent<String>> body = Flux.fromIterable(chunks.subList(0, limit))
                .map(this::toSseEvent);

        if (controls.streamDelayMs() != null) {
            body = body.delayElements(Duration.ofMillis(controls.streamDelayMs()));
        }
        if (!truncated && request.includeStreamUsage()) {
            body = body.concatWith(Mono.fromSupplier(() -> usageEvent(responseId, request, controls)));
        }
        if (!truncated) {
            body = body.concatWith(Mono.just(ServerSentEvent.<String>builder("[DONE]").build()));
        }

        body = body
                .doOnSubscribe(s -> activeStreamTracker.streamStarted())
                .doFinally(signal -> activeStreamTracker.streamFinished());

        Mono<ResponseEntity<Object>> response = Mono.just(ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body((Object) body));
        return applyLatency(response, controls.latencyMs());
    }

    private ServerSentEvent<String> toSseEvent(StreamChunkGenerator.Chunk chunk) {
        var fragment = chunk.toolCall();
        List<ToolCallDto> toolCalls = fragment == null ? List.of() : List.of(new ToolCallDto(
                0, fragment.id(), fragment.id() == null ? null : "function", new FunctionCallDto(fragment.name(), fragment.arguments())));
        var delta = new DeltaDto(chunk.deltaContent(), toolCalls);
        var choice = new StreamChoiceDto(0, delta, chunk.finishReason());
        var payload = new StreamChunkResponseDto(
                chunk.id(), "chat.completion.chunk", Instant.now().getEpochSecond(),
                chunk.model(), List.of(choice), null);
        return ServerSentEvent.builder(writeJson(payload)).build();
    }

    private ServerSentEvent<String> usageEvent(String responseId, ChatCompletionRequestDto request, MockControls controls) {
        var payload = new StreamChunkResponseDto(
                responseId, "chat.completion.chunk", Instant.now().getEpochSecond(),
                request.model(), List.of(), usage(request, controls));
        return ServerSentEvent.builder(writeJson(payload)).build();
    }

    /** The same counts a non-streaming reply to this request reports, so both paths bill alike. */
    private UsageDto usage(ChatCompletionRequestDto request, MockControls controls) {
        int completionTokens = controls.tokens() != null ? controls.tokens() : 12;
        int promptTokens = estimatePromptTokens(request);
        return new UsageDto(promptTokens, completionTokens, promptTokens + completionTokens);
    }

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialise mock stream chunk", e);
        }
    }

    private Mono<ResponseEntity<Object>> applyLatency(Mono<ResponseEntity<Object>> response, Long latencyMs) {
        return latencyMs != null ? Mono.delay(Duration.ofMillis(latencyMs)).then(response) : response;
    }

    private Mono<ResponseEntity<Object>> failureResponse(MockFailure failure, MockControls controls) {
        Long latencyMs = controls.latencyMs();
        Mono<ResponseEntity<Object>> response;
        if (failure.malformedBody()) {
            response = Mono.just(ResponseEntity.status(failure.httpStatus())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body((Object) "{ \"this is not valid json, deliberately truncated"));
        } else {
            var error = new ErrorEnvelopeDto(
                    "https://mock-provider.local/problems/" + failure.errorCode(),
                    failure.errorCode(),
                    failure.httpStatus(),
                    "Injected failure via X-Mock-Fail: " + failure.errorCode(),
                    "/v1/chat/completions");
            response = Mono.just(MockFailureResponse.of(failure, controls).body((Object) error));
        }
        long totalDelay = failure.artificialDelayMs() + (latencyMs != null ? latencyMs : 0);
        return totalDelay > 0 ? Mono.delay(Duration.ofMillis(totalDelay)).then(response) : response;
    }

    private ChatCompletionResponseDto successBody(ChatCompletionRequestDto request, MockControls controls) {
        var toolCall = MockToolCalling.toolCallFor(request.toolNames(), lastRole(request));
        var message = toolCall
                .map(call -> new ChatMessageDto("assistant", null, List.of(new ToolCallDto(
                        null, call.id(), "function", new FunctionCallDto(call.name(), call.arguments()))), null))
                .orElseGet(() -> new ChatMessageDto("assistant", replyText(request, "Mock response for model " + request.model())));
        var choice = new ChoiceDto(0, message, toolCall.isPresent() ? "tool_calls" : "stop");

        return new ChatCompletionResponseDto(
                "mock-" + UUID.randomUUID(),
                "chat.completion",
                Instant.now().getEpochSecond(),
                request.model(),
                List.of(choice),
                usage(request, controls));
    }

    private int estimatePromptTokens(ChatCompletionRequestDto request) {
        return request.messages().stream()
                .mapToInt(m -> Math.max(1, (m.content() == null ? 0 : m.content().length()) / 4))
                .sum();
    }

    private static String lastRole(ChatCompletionRequestDto request) {
        return request.messages().getLast().role();
    }

    private static String streamedText(ChatCompletionRequestDto request) {
        return replyText(request, "Mock streaming response for model " + request.model());
    }

    private static String replyText(ChatCompletionRequestDto request, String defaultText) {
        ChatMessageDto last = request.messages().getLast();
        if (last.attachmentCount() > 0) {
            return MockToolCalling.replyToAttachments(request.model(), last.attachmentCount());
        }
        if (request.asksForItsParameters()) {
            return "Mock received " + request.describeParameters();
        }
        return "tool".equals(last.role())
                ? MockToolCalling.replyToToolResult(request.model(), last.toolCallId(), last.content())
                : defaultText;
    }

    private MockControls parseControls(HttpHeaders headers) {
        Long latency = parseLong(headers.getFirst("X-Mock-Latency"));
        String failMode = headers.getFirst("X-Mock-Fail");
        Double failRate = parseDouble(headers.getFirst("X-Mock-Fail-Rate"));
        Integer streamDelay = parseInt(headers.getFirst("X-Mock-Stream-Delay"));
        Integer truncateAt = parseInt(headers.getFirst("X-Mock-Truncate-At"));
        Integer tokens = parseInt(headers.getFirst("X-Mock-Tokens"));
        return new MockControls(latency, failMode, failRate, streamDelay, truncateAt, tokens, headers.getFirst(MockFailureResponse.RETRY_AFTER_CONTROL));
    }

    private static Long parseLong(String value) {
        return value == null ? null : Long.parseLong(value);
    }

    private static Integer parseInt(String value) {
        return value == null ? null : Integer.parseInt(value);
    }

    private static Double parseDouble(String value) {
        return value == null ? null : Double.parseDouble(value);
    }
}
