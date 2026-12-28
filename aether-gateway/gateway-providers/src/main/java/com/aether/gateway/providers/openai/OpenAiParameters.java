package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.ModelVersion;
import com.aether.gateway.providers.ParameterSupport;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Matcher;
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
            .alsoDroppingDefaults(OpenAiParameters::withoutDefaults)
            .alsoIgnoring(OpenAiParameters::ignoredByModel);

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
            .withTemperatureAtMost(1);

    static final ParameterSupport GROQ = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
            .alsoIgnoring(OpenAiParameters::ignoredByGptOssOnGroq);

    static final ParameterSupport COHERE = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)
            .withPenaltiesAtMost(1)
            .alsoMapping(RequestParameter.TOP_P, OpenAiParameters::withCohereTopP)
            .alsoIgnoring(OpenAiParameters::negativePenalties);

    /** Names OpenAI gives its chat models. {@code gpt-oss} and other open models with a similar name are not among them. */
    private static final Pattern FAMILY = Pattern.compile("(gpt-\\d|gpt-chat|chatgpt-|o\\d|codex-).*");
    private static final Pattern FINE_TUNED = Pattern.compile("^ft:([^:]*).*");
    private static final Pattern O_SERIES = Pattern.compile("(o\\d|codex-).*");
    private static final Pattern VERSIONED = Pattern.compile("gpt-(\\d{1,2})(?:\\.(\\d{1,2}))?(?!\\d).*");
    /** Azure's name for GPT-3.5. */
    private static final String GPT_35 = "gpt-35";
    private static final int FIRST_REASONING_GPT = 500;
    /**
     * The models documented to make parallel calls on this API: GPT-4o in
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure">Azure's
     * model list</a>, GPT-4.1 in OpenAI's <a href="https://developers.openai.com/api/docs/guides/function-calling">function
     * calling guide</a>, GPT-5 in "API and feature support" of Azure's reasoning guide.
     */
    private static final Pattern CALLS_TOOLS_IN_PARALLEL = Pattern.compile("gpt-(4o(-mini)?|4\\.1(-mini|-nano)?|5(-mini|-nano|-pro|-codex)?"
            + "|5\\.1(-chat|-codex|-codex-max)?|5\\.2(-chat|-codex)?|5\\.3-(chat|codex)|5\\.4(-nano|-pro)?|5\\.5|5\\.6(-sol|-terra|-luna)?)"
            + "(-latest)?(-\\d{4}-\\d{2}-\\d{2})?");
    private static final Pattern GROK_WITH_STOP = Pattern.compile("grok-([12]|3(?!-mini))(?![\\d.]).*|grok-.*non-reasoning.*");
    private static final double COHERE_LOWEST_TOP_P = 0.01;
    private static final double COHERE_HIGHEST_TOP_P = 0.99;

    private OpenAiParameters() {
    }

    /**
     * OpenAI's reasoning models answer 400 to parameters they do not
     * support: see "Unsupported parameters" in
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning">Azure's reasoning
     * guide</a>. From GPT-5.1 on, temperature and top_p are taken while
     * the request does not ask for reasoning. An alias without a version
     * is treated as the newest model, a fine-tuned model as its base, and
     * a name that is not OpenAI's as a server that takes what the API has.
     */
    private static Set<RequestParameter> ignoredByModel(ChatCompletionRequest request) {
        String model = baseModel(request.model());
        Set<RequestParameter> ignored = EnumSet.noneOf(RequestParameter.class);
        if (!FAMILY.matcher(model).matches()) {
            return ignored;
        }
        boolean oSeries = O_SERIES.matcher(model).matches();
        int version = oSeries ? 0 : versionOf(model);
        if (!CALLS_TOOLS_IN_PARALLEL.matcher(model).matches()) {
            ignored.add(RequestParameter.PARALLEL_TOOL_CALLS);
        }
        if (oSeries || version >= FIRST_REASONING_GPT || model.contains("-search")) {
            ignored.addAll(Set.of(RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS));
        }
        if (oSeries || takesNoSampling(model, version, request.thinking() != null)) {
            ignored.addAll(Set.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P));
        }
        return ignored;
    }

    private static boolean takesNoSampling(String model, int version, boolean reasoning) {
        boolean chat = version != ModelVersion.NEWEST && model.contains("chat");
        return !chat && !model.contains("astra") && (version == FIRST_REASONING_GPT || (version > FIRST_REASONING_GPT && reasoning));
    }

    /** A model that takes no sampling parameters samples with a temperature and a top_p of 1. */
    private static ChatCompletionRequest withoutDefaults(ChatCompletionRequest request) {
        Set<RequestParameter> ignored = ignoredByModel(request);
        ChatCompletionRequest warm = ignored.contains(RequestParameter.TEMPERATURE) && Double.valueOf(1).equals(request.temperature())
                ? request.withTemperature(null) : request;
        return ignored.contains(RequestParameter.TOP_P) && Double.valueOf(1).equals(request.options().topP())
                ? RequestParameter.TOP_P.removeFrom(warm) : warm;
    }

    /** {@code gpt-4o-mini} for {@code openai/gpt-4o-mini} and for {@code ft:gpt-4o-mini:my-org::id}. */
    private static String baseModel(String model) {
        String base = FINE_TUNED.matcher(model).replaceFirst("$1");
        String name = base.substring(base.lastIndexOf('/') + 1);
        return name.startsWith(GPT_35) ? "gpt-3.5" + name.substring(GPT_35.length()) : name;
    }

    private static int versionOf(String model) {
        Matcher version = VERSIONED.matcher(model);
        return version.matches() ? ModelVersion.of(version) : ModelVersion.NEWEST;
    }

    private static Set<RequestParameter> ignoredByGrok(ChatCompletionRequest request) {
        return request.model().startsWith("grok-") && !GROK_WITH_STOP.matcher(request.model()).matches()
                ? EnumSet.of(RequestParameter.STOP)
                : EnumSet.noneOf(RequestParameter.class);
    }

    /** Listed without parallel tool use in <a href="https://console.groq.com/docs/tool-use/overview">Groq's tool use guide</a>. */
    private static Set<RequestParameter> ignoredByGptOssOnGroq(ChatCompletionRequest request) {
        return request.model().contains("gpt-oss")
                ? EnumSet.of(RequestParameter.PARALLEL_TOOL_CALLS)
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
