package com.aether.gateway.providers.gemini;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ModelVersion;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.aether.gateway.core.domain.RequestParameter.FREQUENCY_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.PRESENCE_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.TEMPERATURE;
import static com.aether.gateway.core.domain.RequestParameter.TOP_K;
import static com.aether.gateway.core.domain.RequestParameter.TOP_P;

/**
 * Request parameters on Gemini models. A penalty has to be below 2. The
 * models from 3.5 on manage their own sampling: temperature, top_p and
 * top_k have no effect, and a penalty is answered with an error. See the
 * parameters of <a href="https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-5-flash-lite">3.5
 * Flash-Lite</a>, and "Sampling parameter deprecation" in
 * <a href="https://aistudio.google.com/docs/whats-new-gemini-3.6">what's new in Gemini 3.6</a>.
 */
public final class GeminiParameters {

    /** Sent for the 2 the chat completions API allows and Gemini's half-open range does not. */
    private static final double HIGHEST_PENALTY = 1.99;
    private static final double DEFAULT_TEMPERATURE = 1;
    private static final double DEFAULT_TOP_P = 0.95;
    private static final int DEFAULT_TOP_K = 64;
    private static final int FIRST_WITHOUT_SAMPLING = 305;
    private static final String FAMILY = "gemini-";
    private static final Pattern VERSIONED = Pattern.compile("gemini-(\\d{1,2})(?:\\.(\\d{1,2}))?(?!\\d)");
    /** Vertex AI documents top_k as fixed for these. */
    private static final int FIRST_WITH_FIXED_TOP_K_ON_VERTEX = 205;
    /** Vertex AI still serves this one with the sampling it had, apart from a fixed top_k. */
    private static final Pattern SAMPLED_ON_VERTEX = Pattern.compile("gemini-3\\.5-flash(?!-lite).*");
    private static final Pattern SPEECH = Pattern.compile("gemini-.*tts.*");
    private static final Pattern NOT_FOR_TEXT = Pattern.compile("gemini-.*(tts|image|audio|live).*");

    /** On the Gemini API. */
    public static final ParameterSupport GEMINI_API = support(GeminiParameters::ignoredOnTheGeminiApi);

    /** On Vertex AI. */
    public static final ParameterSupport VERTEX_AI = support(GeminiParameters::ignoredOnVertexAi);

    private GeminiParameters() {
    }

    private static ParameterSupport support(Function<String, Set<RequestParameter>> ignoredByModel) {
        return ParameterSupport.ignoring(RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)
                .withPenaltiesAtMost(HIGHEST_PENALTY)
                .alsoDroppingDefaults(request -> withoutDefaults(request, ignoredByModel.apply(request.model())))
                .alsoIgnoring(request -> ignoredByModel.apply(request.model()));
    }

    private static Set<RequestParameter> ignoredOnVertexAi(String model) {
        if (SAMPLED_ON_VERTEX.matcher(model).matches() && !NOT_FOR_TEXT.matcher(model).matches()) {
            return EnumSet.of(TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY);
        }
        Set<RequestParameter> ignored = ignoredOnTheGeminiApi(model);
        if (versionOf(model) >= FIRST_WITH_FIXED_TOP_K_ON_VERTEX) {
            ignored.add(TOP_K);
        }
        return ignored;
    }

    private static Set<RequestParameter> ignoredOnTheGeminiApi(String model) {
        if (versionOf(model) >= FIRST_WITHOUT_SAMPLING || SPEECH.matcher(model).matches()) {
            return EnumSet.of(TEMPERATURE, TOP_P, TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY);
        }
        return NOT_FOR_TEXT.matcher(model).matches()
                ? EnumSet.of(FREQUENCY_PENALTY, PRESENCE_PENALTY)
                : EnumSet.noneOf(RequestParameter.class);
    }

    private static ChatCompletionRequest withoutDefaults(ChatCompletionRequest request, Set<RequestParameter> fixed) {
        GenerationOptions options = request.options();
        ChatCompletionRequest warm = fixed.contains(TEMPERATURE) && Double.valueOf(DEFAULT_TEMPERATURE).equals(request.temperature())
                ? request.withTemperature(null) : request;
        ChatCompletionRequest open = fixed.contains(TOP_P) && Double.valueOf(DEFAULT_TOP_P).equals(options.topP())
                ? TOP_P.removeFrom(warm) : warm;
        return fixed.contains(TOP_K) && Integer.valueOf(DEFAULT_TOP_K).equals(options.topK()) ? TOP_K.removeFrom(open) : open;
    }

    /** 0 for a model that is no Gemini, which gets what the API takes in general. */
    private static int versionOf(String model) {
        Matcher version = VERSIONED.matcher(model);
        if (version.find()) {
            return ModelVersion.of(version);
        }
        return model.contains(FAMILY) ? ModelVersion.NEWEST : 0;
    }
}
