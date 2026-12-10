package com.aether.gateway.core.domain.cache;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Issue #111: asks a judge model, through an ordinary chain route, whether a
 * semantically cached answer answers a new request. Only a plain "yes" within
 * {@code timeout} confirms it; a "no", an unclear answer, a timeout or an error
 * all mean the cached entry is not served.
 */
public record SemanticCacheJudge(String route, Duration timeout, Client client) {

    static final int MAX_PART_CHARS = 4000;
    private static final int MAX_ANSWER_TOKENS = 3;
    private static final ExecutorService CALLS = Executors.newVirtualThreadPerTaskExecutor();
    private static final String INSTRUCTION = """
            You check a response cache. Given a new question and an answer that was given \
            to a similar earlier question, reply "yes" if the answer correctly and fully \
            answers the new question, otherwise reply "no". Reply with exactly one word: yes or no.""";

    @FunctionalInterface
    public interface Client {
        String answer(ChatCompletionRequest question);
    }

    public enum Verdict {
        CONFIRMED, REJECTED, TIMEOUT, ERROR;

        public boolean serves() {
            return this == CONFIRMED;
        }

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public SemanticCacheJudge {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(client, "client");
    }

    public Verdict judge(ChatCompletionRequest request, String cachedAnswer) {
        Future<String> answer = CALLS.submit(() -> client.answer(question(request, cachedAnswer)));
        try {
            return parse(answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            answer.cancel(true);
            return Verdict.TIMEOUT;
        } catch (ExecutionException | RuntimeException e) {
            answer.cancel(true);
            return Verdict.ERROR;
        } catch (InterruptedException e) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            return Verdict.ERROR;
        }
    }

    private ChatCompletionRequest question(ChatCompletionRequest request, String cachedAnswer) {
        String latest = request.messages().reversed().stream()
                .filter(m -> "user".equals(m.role()) && m.content() != null)
                .map(ChatMessage::content)
                .findFirst()
                .orElse("");
        String prompt = "New question:\n" + clip(latest) + "\n\nCached answer:\n" + clip(cachedAnswer == null ? "" : cachedAnswer);
        return new ChatCompletionRequest(route,
                List.of(new ChatMessage("system", INSTRUCTION), new ChatMessage("user", prompt)),
                false, 0.0, List.of(), null, null, new GenerationOptions(MAX_ANSWER_TOKENS, List.of(), null, null, null))
                .withAttribution(request.attribution());
    }

    private static String clip(String text) {
        return text.length() > MAX_PART_CHARS ? text.substring(0, MAX_PART_CHARS) : text;
    }

    private static Verdict parse(String answer) {
        String normalised = answer == null ? "" : answer.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        return normalised.equals("yes") ? Verdict.CONFIRMED : Verdict.REJECTED;
    }
}
