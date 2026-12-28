package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.stream.Stream;

/**
 * Decides whether a request a test sends is one the cassette recorded.
 * By default a request matches a recording of the same operation whose
 * model, messages, tools, tool choice, generation parameters, thinking
 * budget and response format are all equal. Tool definitions and schemas
 * are compared as JSON, so key order and whitespace do not matter. The
 * provider's name is not compared, so a cassette keeps working when a
 * provider is renamed or replaced by another.
 *
 * <p>Instances are immutable; every method returns a new one.
 */
public final class MatchRules {

    static final List<String> REQUEST_FIELDS = List.of(
            "model", "messages", "tools", "toolChoice", "temperature", "maxTokens", "stop", "topP", "topK", "seed",
            "frequencyPenalty", "presencePenalty", "logitBias", "parallelToolCalls", "thinking", "responseFormat", "inputs", "dimensions");

    private static final String IGNORED = "(ignored)";

    private final List<FieldPath> ignored;
    private final boolean provider;
    private final BiPredicate<ChatCompletionRequest, ChatCompletionRequest> custom;

    private MatchRules(List<FieldPath> ignored, boolean provider, BiPredicate<ChatCompletionRequest, ChatCompletionRequest> custom) {
        this.ignored = ignored;
        this.provider = provider;
        this.custom = custom;
    }

    public static MatchRules defaults() {
        return new MatchRules(List.of(), false, null);
    }

    /**
     * Leaves these request fields out of the comparison. A field is
     * written as it appears in a mismatch message: {@code temperature},
     * {@code tools}, {@code messages[0].content}, or
     * {@code messages[*].cacheControl} for every message.
     */
    public MatchRules ignoring(String... requestFields) {
        List<FieldPath> added = Stream.of(requestFields).map(FieldPath::parse).toList();
        added.stream().filter(path -> !REQUEST_FIELDS.contains(path.root())).findFirst().ifPresent(unknown -> {
            throw new IllegalArgumentException("Unknown request field \"" + unknown.root() + "\" in ignoring(\"" + unknown + "\"). "
                    + "Request fields: " + String.join(", ", REQUEST_FIELDS) + ".");
        });
        List<FieldPath> all = new ArrayList<>(ignored);
        all.addAll(added);
        return new MatchRules(List.copyOf(all), provider, custom);
    }

    /** Also requires the provider name to be the one that was recorded. */
    public MatchRules matchingProvider() {
        return new MatchRules(ignored, true, custom);
    }

    /**
     * Replaces the field comparison for chat and stream requests with
     * this test of {@code (recorded, received)}. The operation must still
     * be the same, and identical requests are still answered in recorded
     * order. Both requests are as a cassette holds them: masked, and
     * without the fields a cassette does not store. Embedding requests
     * keep the field comparison.
     */
    public MatchRules using(BiPredicate<ChatCompletionRequest, ChatCompletionRequest> sameRequest) {
        return new MatchRules(ignored, provider, Objects.requireNonNull(sameRequest, "sameRequest"));
    }

    /** The request as the comparison sees it: a copy without the ignored fields. */
    @SuppressWarnings("unchecked")
    Map<String, Object> view(Map<String, Object> request) {
        Map<String, Object> seen = (Map<String, Object>) Json.copy(request);
        ignored.forEach(path -> path.forEach(seen, location -> location.blank(IGNORED)));
        return seen;
    }

    boolean comparesProvider() {
        return provider;
    }

    Optional<BiPredicate<ChatCompletionRequest, ChatCompletionRequest>> custom() {
        return Optional.ofNullable(custom);
    }
}
