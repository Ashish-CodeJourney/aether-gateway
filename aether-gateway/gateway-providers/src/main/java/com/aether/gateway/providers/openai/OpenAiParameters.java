package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Request parameters on the APIs that speak OpenAI's chat completions
 * format. They all take the same field names, but not the same fields:
 * each constant names what that provider's own reference rules out or
 * does not list.
 */
public final class OpenAiParameters {

    /** OpenAI itself, Azure OpenAI, and any other server with an OpenAI-compatible API. */
    public static final ParameterSupport OPENAI = ParameterSupport.ignoring(RequestParameter.TOP_K)
            .alsoIgnoring(OpenAiParameters::ignoredByReasoningModel);

    /** The mock provider: OpenAI's fields, whatever the model is called. */
    public static final ParameterSupport MOCK = ParameterSupport.ignoring(RequestParameter.TOP_K);

    static final ParameterSupport OPENROUTER = ParameterSupport.ignoring();

    static final ParameterSupport MISTRAL = ParameterSupport.ignoring(RequestParameter.LOGIT_BIAS);

    static final ParameterSupport DEEPSEEK = ParameterSupport.ignoring(
            RequestParameter.TOP_K, RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY,
            RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS);

    static final ParameterSupport XAI = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
            .alsoIgnoring(OpenAiParameters::ignoredByGrok);

    static final ParameterSupport TOGETHER = ParameterSupport.ignoring(RequestParameter.PARALLEL_TOOL_CALLS)
            .alsoMapping(ParameterSupport.temperatureAtMost(1));

    static final ParameterSupport GROQ = ParameterSupport.ignoring(
            RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS);

    static final ParameterSupport COHERE = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)
            .alsoMapping(ParameterSupport.penaltiesAtMost(1))
            .alsoMapping(OpenAiParameters::withCohereTopP)
            .alsoIgnoring(OpenAiParameters::negativePenalties);

    private static final Pattern O_SERIES = Pattern.compile("o\\d.*");
    private static final Pattern GPT_5 = Pattern.compile("gpt-5(?!\\.)(?!.*chat).*");
    private static final Pattern LATER_REASONING_MODEL = Pattern.compile("gpt-(5\\.\\d+|6(\\.\\d+)?)(?!.*(chat|astra)).*");
    private static final Pattern GROK_REASONING_MODEL = Pattern.compile("grok-(3-mini|[4-9]|[1-9]\\d)(?!.*non-reasoning).*");
    private static final double COHERE_LOWEST_TOP_P = 0.01;
    private static final double COHERE_HIGHEST_TOP_P = 0.99;

    private OpenAiParameters() {
    }

    /**
     * OpenAI's reasoning models answer 400 to parameters they do not
     * support: see "Unsupported parameters" in
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning">Azure's reasoning
     * guide</a>. From GPT-5.1 on, temperature and top_p are taken while
     * the request does not ask for reasoning.
     */
    private static Set<RequestParameter> ignoredByReasoningModel(ChatCompletionRequest request) {
        String model = request.model().substring(request.model().lastIndexOf('/') + 1);
        Set<RequestParameter> ignored = EnumSet.noneOf(RequestParameter.class);
        boolean later = LATER_REASONING_MODEL.matcher(model).matches();
        boolean original = O_SERIES.matcher(model).matches() || GPT_5.matcher(model).matches();
        if (later || original) {
            ignored.addAll(Set.of(RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS));
        }
        if (original || (later && request.thinking() != null)) {
            ignored.addAll(Set.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P));
        }
        return ignored;
    }

    private static Set<RequestParameter> ignoredByGrok(ChatCompletionRequest request) {
        return GROK_REASONING_MODEL.matcher(request.model()).matches()
                ? EnumSet.of(RequestParameter.STOP)
                : EnumSet.noneOf(RequestParameter.class);
    }

    private static ChatCompletionRequest withCohereTopP(ChatCompletionRequest request) {
        GenerationOptions options = request.options();
        return options.topP() == null ? request : request.withOptions(
                options.withTopP(Math.clamp(options.topP(), COHERE_LOWEST_TOP_P, COHERE_HIGHEST_TOP_P)));
    }

    private static Set<RequestParameter> negativePenalties(ChatCompletionRequest request) {
        Set<RequestParameter> negative = EnumSet.noneOf(RequestParameter.class);
        if (isNegative(request.options().frequencyPenalty())) {
            negative.add(RequestParameter.FREQUENCY_PENALTY);
        }
        if (isNegative(request.options().presencePenalty())) {
            negative.add(RequestParameter.PRESENCE_PENALTY);
        }
        return negative;
    }

    private static boolean isNegative(Double value) {
        return value != null && value < 0;
    }
}
