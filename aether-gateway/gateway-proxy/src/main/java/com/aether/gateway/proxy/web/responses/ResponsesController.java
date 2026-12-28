package com.aether.gateway.proxy.web.responses;

import com.aether.gateway.proxy.web.ChatCompletionController;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.proxy.web.RequestFields;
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
import tools.jackson.databind.exc.JsonNodeException;

import java.time.Instant;
import java.util.UUID;

@RestController
public class ResponsesController {

    private final ChatCompletionController chatCompletionController;

    public ResponsesController(ChatCompletionController chatCompletionController) {
        this.chatCompletionController = chatCompletionController;
    }

    @PostMapping("/v1/responses")
    public Mono<ResponseEntity<Object>> responses(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Aether-No-Cache", required = false) String noCacheHeader,
            @RequestHeader(value = "X-Aether-Cache-Threshold", required = false) String thresholdHeader,
            @RequestHeader(value = "X-Aether-Session-Id", required = false) String sessionIdHeader,
            @RequestHeader(value = "X-Aether-Tier", required = false) String tierHeader,
            @RequestBody JsonNode body,
            ServerHttpRequest httpRequest) {
        ChatCompletionRequestDto request;
        try {
            request = ResponsesRequestTranslation.toChatRequest(body);
        } catch (IllegalArgumentException e) {
            return Mono.just(invalidRequest(e.getMessage()));
        } catch (JsonNodeException e) {
            return Mono.just(invalidRequest(RequestFields.WRONG_TYPE));
        }
        return chatCompletionController
                .complete(authorization, noCacheHeader, thresholdHeader, null, sessionIdHeader, tierHeader, request, httpRequest)
                .map(response -> toResponses(response, request.model()));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<Object> unreadableRequest(ServerWebInputException e) {
        return invalidRequest("The request body is not valid JSON or is missing.");
    }

    private static ResponseEntity<Object> invalidRequest(String message) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(ResponsesResponseTranslation.toError(
                new ErrorEnvelopeDto("https://aether.dev/problems/invalid_request", "invalid_request",
                        HttpStatus.BAD_REQUEST.value(), message, "/v1/responses")));
    }

    private static ResponseEntity<Object> toResponses(ResponseEntity<Object> response, String model) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders());
        return switch (response.getBody()) {
            case ChatCompletionResponseDto completion -> builder.body(ResponsesResponseTranslation.toResponse(completion));
            case ErrorEnvelopeDto error -> builder.contentType(MediaType.APPLICATION_JSON).body(ResponsesResponseTranslation.toError(error));
            case Flux<?> events -> builder.body(responsesEvents(events, model));
            case null, default -> response;
        };
    }

    private static Flux<ServerSentEvent<String>> responsesEvents(Flux<?> chatEvents, String model) {
        ResponsesStreamTranslation.Step start = ResponsesStreamTranslation.start(
                "resp_" + UUID.randomUUID(), model, Instant.now().getEpochSecond());
        return chatEvents.ofType(ServerSentEvent.class)
                .map(event -> String.valueOf(event.data()))
                .scan(start, (step, data) -> ResponsesStreamTranslation.next(step.state(), data))
                .flatMapIterable(ResponsesStreamTranslation.Step::events)
                .map(event -> ServerSentEvent.builder(event.toString()).event(event.path("type").asString()).build());
    }
}
