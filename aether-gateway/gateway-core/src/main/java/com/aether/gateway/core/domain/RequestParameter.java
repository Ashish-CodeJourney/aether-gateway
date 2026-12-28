package com.aether.gateway.core.domain;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * The optional parameters of a chat request that tune how the answer is
 * generated. No provider supports all of them. One that a provider has no
 * equivalent for is left out of the call and reported as ignored, by its
 * {@link #wireName()}, so that it is never dropped in silence.
 */
public enum RequestParameter {

    TEMPERATURE("temperature", r -> r.temperature() != null, r -> r.withTemperature(null)),
    TOP_P("top_p", r -> r.options().topP() != null, options(o -> o.withTopP(null))),
    TOP_K("top_k", r -> r.options().topK() != null, options(o -> o.withTopK(null))),
    MAX_TOKENS("max_tokens", r -> r.options().maxTokens() != null, options(o -> o.withMaxTokens(null))),
    STOP("stop", r -> !r.options().stop().isEmpty(), options(o -> o.withStop(null))),
    SEED("seed", r -> r.options().seed() != null, options(o -> o.withSeed(null))),
    FREQUENCY_PENALTY("frequency_penalty", r -> isNonZero(r.options().frequencyPenalty()), options(o -> o.withFrequencyPenalty(null))),
    PRESENCE_PENALTY("presence_penalty", r -> isNonZero(r.options().presencePenalty()), options(o -> o.withPresencePenalty(null))),
    LOGIT_BIAS("logit_bias", r -> !r.options().logitBias().isEmpty(), options(o -> o.withLogitBias(null))),
    PARALLEL_TOOL_CALLS("parallel_tool_calls", r -> !r.tools().isEmpty() && Boolean.FALSE.equals(r.options().parallelToolCalls()),
            options(o -> o.withParallelToolCalls(null)));

    private final String wireName;
    private final Predicate<ChatCompletionRequest> askedFor;
    private final UnaryOperator<ChatCompletionRequest> removal;

    RequestParameter(String wireName, Predicate<ChatCompletionRequest> askedFor, UnaryOperator<ChatCompletionRequest> removal) {
        this.wireName = wireName;
        this.askedFor = askedFor;
        this.removal = removal;
    }

    /** The parameters {@code request} asks for. */
    public static Set<RequestParameter> askedForBy(ChatCompletionRequest request) {
        Set<RequestParameter> asked = EnumSet.noneOf(RequestParameter.class);
        Arrays.stream(values()).filter(parameter -> parameter.isAskedForBy(request)).forEach(asked::add);
        return Collections.unmodifiableSet(asked);
    }

    /** The parameter's name in the chat completions API, such as {@code frequency_penalty}. */
    public String wireName() {
        return wireName;
    }

    /**
     * Whether leaving this parameter out could change the answer. False
     * when the request does not set it, and when the value it sets is what
     * happens without it: a penalty of zero, an empty {@code logit_bias},
     * {@code parallel_tool_calls: true}, or any
     * {@code parallel_tool_calls} on a request that offers no tools.
     */
    public boolean isAskedForBy(ChatCompletionRequest request) {
        return askedFor.test(request);
    }

    /** The same request without this parameter. */
    public ChatCompletionRequest removeFrom(ChatCompletionRequest request) {
        return removal.apply(request);
    }

    private static UnaryOperator<ChatCompletionRequest> options(UnaryOperator<GenerationOptions> change) {
        return request -> request.withOptions(change.apply(request.options()));
    }

    private static boolean isNonZero(Double value) {
        return value != null && value != 0;
    }
}
