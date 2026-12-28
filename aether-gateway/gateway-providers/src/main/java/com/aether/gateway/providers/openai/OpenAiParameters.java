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
 * does not list. The models that are sent what the gateway did not
 * always send are in {@link com.aether.gateway.providers.DocumentedParameters}.
 */
public final class OpenAiParameters {

    private static final String DATE = "(-\\d{4}-\\d{2}-\\d{2})?";

    /** What the gateway did not always send to these APIs. */
    private static final RequestParameter[] NEWLY_SENT = {
            RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS,
            RequestParameter.PARALLEL_TOOL_CALLS};

    /** Take no sampling parameters at all; a fine-tuned model follows the one it is based on. */
    private static final Pattern NEVER_SAMPLED = Pattern.compile(
            orFineTuned("(o1|o3|o3-mini|o3-pro|o4-mini|codex-mini|gpt-5(-mini|-nano|-pro|-codex)?)" + DATE));
    /** Take temperature and top_p while the request does not ask for reasoning. */
    private static final Pattern SAMPLED_UNLESS_REASONING = Pattern.compile("gpt-(5\\.1(-codex(-mini|-max)?)?|5\\.2(-codex)?|5\\.3-codex"
            + "|5\\.4(-mini|-nano|-pro)?|5\\.5|5\\.6-(sol|terra|luna)|6-(sol|luna)|6\\.1-(sol|terra)|6\\.2-sol)" + DATE);

    /**
     * An OpenAI-compatible server the operator chose: it is sent what it
     * is asked for, whatever its models are called, but no value that
     * asks for nothing.
     */
    static final ParameterSupport ANY_SERVER = ParameterSupport.ignoring(RequestParameter.TOP_K).leavingOutDefaultsOf(
            RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS);

    /** OpenAI itself. */
    public static final ParameterSupport OPENAI = openAiModels("openai");

    /** Azure OpenAI, where the name is that of a deployment: one called like its model gets the model's parameters. */
    public static final ParameterSupport AZURE_OPENAI = openAiModels("azure-openai");

    /** The mock provider: OpenAI's fields, whatever the model is called. */
    public static final ParameterSupport MOCK = ANY_SERVER;

    static final ParameterSupport OPENROUTER = documented("openrouter");

    static final ParameterSupport MISTRAL = documented("mistral");

    static final ParameterSupport DEEPSEEK = documented("deepseek", RequestParameter.SEED);

    /** The models that reason reject {@code stop}. */
    static final ParameterSupport XAI = documented("xai")
            .neverSendingTo(Pattern.compile("grok-4\\.([3567](-latest)?|20-0309-reasoning)"), RequestParameter.STOP);

    static final ParameterSupport TOGETHER = documented("together").withTemperatureAtMost(1);

    static final ParameterSupport GROQ = documented("groq");

    static final ParameterSupport COHERE = documented("cohere")
            .withPenaltiesAtMost(1)
            .alsoMapping(RequestParameter.TOP_P, OpenAiParameters::withCohereTopP)
            .alsoIgnoring(OpenAiParameters::negativePenalties);

    private static final double COHERE_LOWEST_TOP_P = 0.01;
    private static final double COHERE_HIGHEST_TOP_P = 0.99;

    private OpenAiParameters() {
    }

    private static ParameterSupport documented(String type, RequestParameter... ignored) {
        return ParameterSupport.ignoring(ignored).sendingOnlyWhereDocumented(type, NEWLY_SENT);
    }

    /**
     * The reasoning models answer 400 to parameters they do not support:
     * see "Unsupported parameters" in
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning">Azure's reasoning
     * guide</a>.
     */
    private static ParameterSupport openAiModels(String type) {
        return documented(type)
                .alsoDroppingDefaults(OpenAiParameters::withoutDefaults)
                .alsoIgnoring(request -> takesNoSampling(request)
                        ? EnumSet.of(RequestParameter.TEMPERATURE, RequestParameter.TOP_P) : EnumSet.noneOf(RequestParameter.class));
    }

    /** {@code ft:gpt-4o-mini:my-org::id} for {@code gpt-4o-mini}. */
    private static String orFineTuned(String models) {
        return "(" + models + ")|ft:(" + models + "):.*";
    }

    private static boolean takesNoSampling(ChatCompletionRequest request) {
        return NEVER_SAMPLED.matcher(request.model()).matches()
                || request.thinking() != null && SAMPLED_UNLESS_REASONING.matcher(request.model()).matches();
    }

    /** A model that takes no sampling parameters samples with a temperature and a top_p of 1. */
    private static ChatCompletionRequest withoutDefaults(ChatCompletionRequest request) {
        if (!takesNoSampling(request)) {
            return request;
        }
        ChatCompletionRequest warm = Double.valueOf(1).equals(request.temperature()) ? request.withTemperature(null) : request;
        return Double.valueOf(1).equals(request.options().topP()) ? RequestParameter.TOP_P.removeFrom(warm) : warm;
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
