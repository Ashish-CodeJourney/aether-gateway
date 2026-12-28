package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Request parameters on Claude models, whichever platform serves them.
 * Claude has no penalties, seed or token biases, and its temperature ends
 * at 1. Which of temperature, top_p and top_k a model takes depends on
 * its version and on thinking: see "Sampling parameters" in Anthropic's
 * <a href="https://platform.claude.com/docs/en/build-with-claude/thinking/reference/configuration">thinking
 * configuration reference</a>. A model whose name gives no version, such
 * as an inference profile, is sent what the request asks for.
 */
public final class ClaudeParameters {

    /** For the Messages API, on Anthropic's own endpoint, Bedrock and Vertex AI. */
    static final ParameterSupport MESSAGES_API = ParameterSupport
            .ignoring(RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
            .alsoMapping(ParameterSupport.temperatureAtMost(1))
            .alsoMapping(ClaudeParameters::withoutDefaults)
            .alsoIgnoring(ClaudeParameters::ignoredByModel);

    private static final Pattern VERSIONED = Pattern.compile("claude-[a-z]+-(\\d{1,2})(?:-(\\d{1,2}))?(?!\\d)");
    private static final int FIRST_WITHOUT_SAMPLING = 407;
    private static final int FIRST_WITH_ONE_OF_TEMPERATURE_AND_TOP_P = 405;
    private static final double LOWEST_TOP_P_WHILE_THINKING = 0.95;
    private static final double DEFAULT_TOP_P = 0.99;

    private ClaudeParameters() {
    }

    /** A value a model accepts only because it is what the model does anyway need not be sent. */
    public static ChatCompletionRequest withoutDefaults(ChatCompletionRequest request) {
        boolean fixed = takesNoSampling(request.model());
        ChatCompletionRequest cooled = (fixed || request.thinking() != null) && Double.valueOf(1).equals(request.temperature())
                ? request.withTemperature(null) : request;
        Double topP = cooled.options().topP();
        return fixed && topP != null && topP >= DEFAULT_TOP_P ? cooled.withOptions(cooled.options().withTopP(null)) : cooled;
    }

    public static Set<RequestParameter> ignoredByModel(ChatCompletionRequest request) {
        if (takesNoSampling(request.model())) {
            return EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P, RequestParameter.TOP_K);
        }
        Double topP = request.options().topP();
        if (request.thinking() != null) {
            return topP != null && topP < LOWEST_TOP_P_WHILE_THINKING
                    ? EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P, RequestParameter.TOP_K)
                    : EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_K);
        }
        return request.temperature() != null && versionOf(request.model()) >= FIRST_WITH_ONE_OF_TEMPERATURE_AND_TOP_P
                ? EnumSet.of(RequestParameter.TOP_P)
                : EnumSet.noneOf(RequestParameter.class);
    }

    private static boolean takesNoSampling(String model) {
        return model.contains("claude-mythos-preview") || versionOf(model) >= FIRST_WITHOUT_SAMPLING;
    }

    /** 405 for version 4.5; 0 for a name that does not say, which older models' names do not in this form. */
    private static int versionOf(String model) {
        Matcher version = VERSIONED.matcher(model);
        if (!version.find()) {
            return 0;
        }
        int minor = version.group(2) == null ? 0 : Integer.parseInt(version.group(2));
        return Integer.parseInt(version.group(1)) * 100 + minor;
    }
}
