package com.aether.gateway.core.domain.tiering;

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
 * Issue #28's optional classifier: asks a small model, through an ordinary
 * chain route, whether a request needs the strong tier. The model must
 * answer within {@code budget}; a timeout, an error or an answer naming
 * neither tier sends the request to the strong tier.
 */
public record ModelTierClassifier(String route, Duration budget, TierModelClient client) implements TierClassifier {

    static final int MAX_PROMPT_CHARS = 4000;
    private static final int MAX_ANSWER_TOKENS = 5;
    private static final ExecutorService CALLS = Executors.newVirtualThreadPerTaskExecutor();
    private static final String INSTRUCTION = """
            You route requests between a cheap model and a strong model. \
            Reply "cheap" if a small, fast model can answer the user's request well, \
            or "strong" if it needs careful reasoning, code, maths or long-form writing. \
            Reply with exactly one word: cheap or strong.""";

    public ModelTierClassifier {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(budget, "budget");
        Objects.requireNonNull(client, "client");
    }

    public static ModelTierClassifier unbound(String route, Duration budget) {
        return new ModelTierClassifier(route, budget, TierModelClient.UNAVAILABLE);
    }

    @Override
    public boolean callsModel() {
        return true;
    }

    @Override
    public TierClassifier bind(TierModelClient modelClient) {
        return new ModelTierClassifier(route, budget, modelClient);
    }

    @Override
    public Tier classify(ChatCompletionRequest request) {
        Future<String> answer = CALLS.submit(() -> client.answer(question(request)));
        try {
            return parse(answer.get(budget.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException | ExecutionException | RuntimeException e) {
            answer.cancel(true);
            return Tier.STRONG;
        } catch (InterruptedException e) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            return Tier.STRONG;
        }
    }

    private ChatCompletionRequest question(ChatCompletionRequest request) {
        String latest = request.messages().reversed().stream()
                .filter(m -> "user".equals(m.role()) && m.content() != null)
                .map(ChatMessage::content)
                .findFirst()
                .orElse("");
        String prompt = latest.length() > MAX_PROMPT_CHARS ? latest.substring(0, MAX_PROMPT_CHARS) : latest;
        return new ChatCompletionRequest(route,
                List.of(new ChatMessage("system", INSTRUCTION), new ChatMessage("user", prompt)),
                false, 0.0, List.of(), null, null, new GenerationOptions(MAX_ANSWER_TOKENS, List.of(), null, null, null));
    }

    private static Tier parse(String answer) {
        String normalised = answer == null ? "" : answer.trim().toLowerCase(Locale.ROOT);
        boolean cheap = normalised.contains("cheap");
        boolean strong = normalised.contains("strong");
        return cheap && !strong ? Tier.CHEAP : Tier.STRONG;
    }
}
