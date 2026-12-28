package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Request parameters on Claude models, whichever platform serves them.
 * Claude has no penalties, seed or token biases, and its temperature ends
 * at 1. Which of temperature, top_p and top_k a model takes depends on
 * its version and on thinking: see "Sampling parameters" in Anthropic's
 * <a href="https://platform.claude.com/docs/en/build-with-claude/thinking/reference/configuration">thinking
 * configuration reference</a>. Any name that is not a documented model's,
 * on whichever platform, is sent what the request asks for.
 */
public final class ClaudeParameters {

    /** From Claude 4.7 on, and Mythos Preview. */
    private static final String WITHOUT_SAMPLING = "(fable|mythos)-5(-1|-2)?|mythos-preview|opus-(4-7|4-8|5|5-5|5-6)|sonnet-(5|5-5|5-6)|haiku-5-5";
    /** Claude 4.5 and 4.6. */
    private static final String WITH_ONE_OF_TEMPERATURE_AND_TOP_P = "opus-4-[56]|sonnet-4-[56]|haiku-4-5";
    /**
     * The models of Anthropic's
     * <a href="https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use">parallel tool use</a>
     * page, which covers Bedrock and Vertex AI as well.
     */
    private static final String WITH_PARALLEL_TOOLS = WITHOUT_SAMPLING + "|opus-4-[56]|sonnet-4-6|haiku-4-5";

    /** For the Messages API, on Anthropic's own endpoint, Bedrock and Vertex AI. */
    static final ParameterSupport MESSAGES_API = ParameterSupport
            .ignoring(RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
            .sendingOnlyTo(named(WITH_PARALLEL_TOOLS), RequestParameter.PARALLEL_TOOL_CALLS)
            .withTemperatureAtMost(1)
            .alsoDroppingDefaults(ClaudeParameters::withoutDefaults)
            .alsoIgnoring(ClaudeParameters::ignoredByModel);

    private static final Pattern NOT_SAMPLED = named(WITHOUT_SAMPLING);
    private static final Pattern SAMPLED_ONE_WAY = named(WITH_ONE_OF_TEMPERATURE_AND_TOP_P);
    private static final double LOWEST_TOP_P_WHILE_THINKING = 0.95;
    /** The one value the newer models accept, and the 1 that is the default of the chat completions API. */
    private static final Set<Double> DEFAULT_TOP_P = Set.of(0.99, 1.0);

    private ClaudeParameters() {
    }

    /** A value a model accepts only because it is what the model does anyway need not be sent. */
    public static ChatCompletionRequest withoutDefaults(ChatCompletionRequest request) {
        boolean fixed = takesNoSampling(request.model());
        ChatCompletionRequest cooled = (fixed || request.thinking() != null) && Double.valueOf(1).equals(request.temperature())
                ? request.withTemperature(null) : request;
        Double topP = cooled.options().topP();
        return fixed && topP != null && DEFAULT_TOP_P.contains(topP) ? cooled.withOptions(cooled.options().withTopP(null)) : cooled;
    }

    public static Set<RequestParameter> ignoredByModel(ChatCompletionRequest request) {
        if (takesNoSampling(request.model())) {
            return EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P, RequestParameter.TOP_K);
        }
        boolean oneWay = SAMPLED_ONE_WAY.matcher(request.model()).matches();
        Double topP = request.options().topP();
        if (request.thinking() != null) {
            return oneWay && topP != null && topP < LOWEST_TOP_P_WHILE_THINKING
                    ? EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P, RequestParameter.TOP_K)
                    : EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_K);
        }
        return oneWay && request.temperature() != null ? EnumSet.of(RequestParameter.TOP_P) : EnumSet.noneOf(RequestParameter.class);
    }

    private static boolean takesNoSampling(String model) {
        return NOT_SAMPLED.matcher(model).matches();
    }

    /**
     * {@code claude-opus-4-5} as each platform writes it: with a date, with
     * {@code @} and a date or {@code default} on Vertex AI, and on Bedrock behind
     * {@code anthropic.} or a region and with a version.
     */
    private static Pattern named(String models) {
        return Pattern.compile("(([a-z]+\\.)?anthropic\\.)?claude-(" + models + ")([-@]\\d{8}|@default)?(-v\\d+(:\\d+)?)?");
    }
}
