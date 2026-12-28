package com.aether.gateway.providers.gemini;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.aether.gateway.core.domain.RequestParameter.FREQUENCY_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.LOGIT_BIAS;
import static com.aether.gateway.core.domain.RequestParameter.PARALLEL_TOOL_CALLS;
import static com.aether.gateway.core.domain.RequestParameter.PRESENCE_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.TEMPERATURE;
import static com.aether.gateway.core.domain.RequestParameter.TOP_K;
import static com.aether.gateway.core.domain.RequestParameter.TOP_P;

/**
 * Request parameters on Gemini models. The newer ones manage their own
 * sampling: temperature, top_p and top_k have no effect, and a penalty is
 * answered with an error. See "Sampling parameter deprecation" in
 * <a href="https://aistudio.google.com/docs/whats-new-gemini-3.6">what's new in Gemini 3.6</a>
 * and Firebase's
 * <a href="https://firebase.google.com/docs/ai-logic/model-parameters">model parameters</a>.
 * Patterns name documented models in full: see
 * {@link ParameterSupport#sendingOnlyTo}.
 */
public final class GeminiParameters {

    /** Sent for the 2 the chat completions API allows and Gemini's half-open range does not. */
    private static final double HIGHEST_PENALTY = 1.99;
    private static final double DEFAULT_TEMPERATURE = 1;
    private static final double DEFAULT_TOP_P = 0.95;
    private static final int DEFAULT_TOP_K = 64;

    /**
     * Names the Gemini API answers with another model, whose rules apply:
     * see its <a href="https://aistudio.google.com/docs/deprecations">deprecations</a>.
     * Vertex AI has no such redirects.
     */
    private static final Map<String, String> REDIRECTED = Map.of(
            "gemini-2.5-pro", "gemini-3.8-flash",
            "gemini-2.5-flash", "gemini-3.5-flash-lite",
            "gemini-3.5-flash", "gemini-3.6-flash",
            "gemini-3.7-flash", "gemini-3.8-flash",
            "gemini-4-argon", "gemini-4-carbon");

    /** {@code gemini-3.5-flash} is not here: Vertex AI still serves it, with sampling. */
    private static final Pattern NOT_SAMPLED = Pattern.compile("gemini-(3\\.5-flash-lite|3\\.[678]-flash|4-(argon|carbon|neon|hydrogen)|helium"
            + "|nano-banana-(2\\.1|3)|2\\.5-(flash|pro)-preview-tts|3\\.1-flash-tts-preview|3\\.8-flash(-lite)?-tts)");
    private static final Pattern FIXED_TOP_K_ON_VERTEX = Pattern.compile(
            "gemini-(2\\.5-flash(-lite)?|3\\.1-pro-preview(-customtools)?|3\\.1-flash-lite|3\\.5-flash)");
    /**
     * In service on Vertex AI and before Gemini 3.6 Flash, from which on the
     * <a href="https://docs.cloud.google.com/vertex-ai/generative-ai/docs/model-reference/inference">reference</a>
     * says a penalty returns an error.
     */
    private static final Pattern PENALISED_ON_VERTEX = Pattern.compile("gemini-3\\.1-(pro-preview|flash-lite)");

    /** On the Gemini API, which documents no model in service as taking penalties. */
    public static final ParameterSupport GEMINI_API = withSamplingOf(GeminiParameters::ignoredOnTheGeminiApi)
            .alsoIgnoring(request -> EnumSet.of(FREQUENCY_PENALTY, PRESENCE_PENALTY));

    /** On Vertex AI. */
    public static final ParameterSupport VERTEX_AI = withSamplingOf(GeminiParameters::ignoredOnVertexAi)
            .sendingOnlyTo(PENALISED_ON_VERTEX, FREQUENCY_PENALTY, PRESENCE_PENALTY)
            .withPenaltiesAtMost(HIGHEST_PENALTY);

    private GeminiParameters() {
    }

    private static ParameterSupport withSamplingOf(Function<String, Set<RequestParameter>> ignoredByModel) {
        return ParameterSupport.ignoring(LOGIT_BIAS, PARALLEL_TOOL_CALLS)
                .alsoDroppingDefaults(request -> withoutDefaults(request, ignoredByModel.apply(request.model())))
                .alsoIgnoring(request -> ignoredByModel.apply(request.model()));
    }

    private static Set<RequestParameter> ignoredOnTheGeminiApi(String model) {
        return ignoredByModel(REDIRECTED.getOrDefault(model, model));
    }

    private static Set<RequestParameter> ignoredOnVertexAi(String model) {
        return FIXED_TOP_K_ON_VERTEX.matcher(model).matches() ? EnumSet.of(TOP_K) : ignoredByModel(model);
    }

    private static Set<RequestParameter> ignoredByModel(String model) {
        return NOT_SAMPLED.matcher(model).matches() ? EnumSet.of(TEMPERATURE, TOP_P, TOP_K) : EnumSet.noneOf(RequestParameter.class);
    }

    private static ChatCompletionRequest withoutDefaults(ChatCompletionRequest request, Set<RequestParameter> fixed) {
        GenerationOptions options = request.options();
        ChatCompletionRequest warm = fixed.contains(TEMPERATURE) && Double.valueOf(DEFAULT_TEMPERATURE).equals(request.temperature())
                ? request.withTemperature(null) : request;
        ChatCompletionRequest open = fixed.contains(TOP_P) && Double.valueOf(DEFAULT_TOP_P).equals(options.topP())
                ? TOP_P.removeFrom(warm) : warm;
        return fixed.contains(TOP_K) && Integer.valueOf(DEFAULT_TOP_K).equals(options.topK()) ? TOP_K.removeFrom(open) : open;
    }
}
