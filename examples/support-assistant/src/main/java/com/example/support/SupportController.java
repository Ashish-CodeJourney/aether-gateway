package com.example.support;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/support")
class SupportController {

    private static final Logger log = LoggerFactory.getLogger(SupportController.class);

    private final SupportAssistant assistant;
    private final AsyncTaskExecutor executor;

    SupportController(SupportAssistant assistant, AsyncTaskExecutor applicationTaskExecutor) {
        this.assistant = assistant;
        this.executor = applicationTaskExecutor;
    }

    @PostMapping("/answers")
    SupportAnswer answer(@Valid @RequestBody Question question) {
        return assistant.answer(question.question());
    }

    /**
     * Server-sent events: a {@code delta} event per piece of the answer, then
     * one {@code summary} event with the same body as {@code /answers}, or
     * one {@code error} event. The status line has gone out before the first
     * provider is tried, so a failure cannot be a 503 here.
     */
    @PostMapping(path = "/answers/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter streamAnswer(@Valid @RequestBody Question question) {
        // No emitter timeout: the assistant bounds every streamed reply itself (support.assistant.stream-timeout).
        SseEmitter emitter = new SseEmitter(0L);
        executor.execute(() -> streamTo(emitter, question.question()));
        return emitter;
    }

    private void streamTo(SseEmitter emitter, String question) {
        try {
            SupportAnswer answer = assistant.stream(question, piece -> send(emitter, "delta", new Delta(piece)));
            send(emitter, "summary", answer);
            emitter.complete();
        } catch (UncheckedIOException clientGone) {
            emitter.completeWithError(clientGone);
        } catch (AssistantUnavailableException e) {
            sendError(emitter, unavailable(e));
        } catch (RuntimeException e) {
            log.error("The answer failed part way", e);
            sendError(emitter, problem("stream_failed", "The answer could not be completed. Please try again."));
        }
    }

    private static void sendError(SseEmitter emitter, ProblemDetail problem) {
        try {
            send(emitter, "error", problem);
            emitter.complete();
        } catch (UncheckedIOException clientGone) {
            emitter.completeWithError(clientGone);
        }
    }

    /** Throws when the client has gone, which makes the assistant cancel the provider call. */
    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @ExceptionHandler(AssistantUnavailableException.class)
    ProblemDetail unavailable(AssistantUnavailableException failure) {
        log.warn("Assistant unavailable ({}): {}", failure.code(), failure.getMessage());
        return problem(failure.code(), "No model provider could answer. Please try again shortly.");
    }

    private static ProblemDetail problem(String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, detail);
        problem.setTitle("Assistant unavailable");
        problem.setProperty("code", code);
        return problem;
    }

    record Question(@NotBlank String question) {
    }

    /** JSON, not bare text: an event-stream client drops a leading space from a data line. */
    record Delta(String text) {
    }
}
