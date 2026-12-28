package com.aether.gateway.providers.gemini;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Request parameters on Gemini models, on the Gemini API and on Vertex
 * AI. A penalty has to be below 2. From Gemini 3.6 on, models ignore
 * temperature, top_p and top_k and answer a request with a penalty with
 * an error.
 */
public final class GeminiParameters {

    /** Sent for the 2 the chat completions API allows and Gemini's half-open range does not. */
    private static final double HIGHEST_PENALTY = 1.99;
    private static final Pattern VERSIONED = Pattern.compile("gemini-(\\d{1,2})(?:\\.(\\d{1,2}))?(?!\\d)");
    private static final int FIRST_WITHOUT_SAMPLING = 306;

    public static final ParameterSupport SUPPORT = ParameterSupport
            .ignoring(RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)
            .alsoMapping(ParameterSupport.penaltiesAtMost(HIGHEST_PENALTY))
            .alsoIgnoring(GeminiParameters::ignoredByModel);

    private GeminiParameters() {
    }

    private static Set<RequestParameter> ignoredByModel(ChatCompletionRequest request) {
        return versionOf(request.model()) >= FIRST_WITHOUT_SAMPLING
                ? EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P, RequestParameter.TOP_K,
                        RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY)
                : EnumSet.noneOf(RequestParameter.class);
    }

    private static int versionOf(String model) {
        Matcher version = VERSIONED.matcher(model);
        if (!version.find()) {
            return 0;
        }
        int minor = version.group(2) == null ? 0 : Integer.parseInt(version.group(2));
        return Integer.parseInt(version.group(1)) * 100 + minor;
    }
}
