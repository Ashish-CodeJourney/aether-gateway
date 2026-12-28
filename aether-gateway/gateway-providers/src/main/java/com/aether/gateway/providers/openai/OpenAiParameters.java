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
 * does not list. Patterns name documented models in full: see
 * {@link ParameterSupport#sendingOnlyTo}.
 */
public final class OpenAiParameters {

    private static final String DATE = "(-\\d{4}-\\d{2}-\\d{2})?";

    /**
     * The models that do not reason. The penalties and {@code logit_bias}
     * are in the reference of the endpoint, and only reasoning models are
     * documented as rejecting them.
     */
    private static final String NOT_REASONING = "(gpt-4o(-mini)?|gpt-4\\.1(-mini|-nano)?|gpt-4(-turbo)?)" + DATE + "|gpt-4-\\d{4}";
    /**
     * On the chat completions API: see "API and feature support" in
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning">Azure's reasoning
     * guide</a>. {@code gpt-5.4-mini} and the o-series are listed there as
     * not making parallel calls, and GPT-6 takes no tools on this API
     * unless reasoning is off.
     */
    private static final String GPT_5_WITH_PARALLEL_TOOLS = "gpt-5(-mini|-nano|\\.1|\\.2|\\.4|\\.4-nano|\\.5|\\.6-sol|\\.6-terra|\\.6-luna)?" + DATE;

    /** Take no sampling parameters at all; a fine-tuned model follows the one it is based on. */
    private static final Pattern NEVER_SAMPLED = Pattern.compile(
            orFineTuned("(o1|o3|o3-mini|o3-pro|o4-mini|codex-mini|gpt-5(-mini|-nano|-pro|-codex)?)" + DATE));
    /** Take temperature and top_p while the request does not ask for reasoning. */
    private static final Pattern SAMPLED_UNLESS_REASONING = Pattern.compile("gpt-(5\\.1(-codex(-mini|-max)?)?|5\\.2(-codex)?|5\\.3-codex"
            + "|5\\.4(-mini|-nano|-pro)?|5\\.5|5\\.6-(sol|terra|luna)|6-(sol|luna)|6\\.1-(sol|terra)|6\\.2-sol)" + DATE);

    /** An OpenAI-compatible server the operator chose: it is sent what it is asked for, whatever its models are called. */
    static final ParameterSupport ANY_SERVER = ParameterSupport.ignoring(RequestParameter.TOP_K);

    /**
     * OpenAI itself. Parallel tool calls: OpenAI's
     * <a href="https://developers.openai.com/api/docs/guides/function-calling">function calling guide</a>
     * and <a href="https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide">GPT-4.1 guide</a>.
     */
    public static final ParameterSupport OPENAI = openAiModels(
            orFineTuned(NOT_REASONING + "|gpt-3\\.5-turbo(-\\d{4})?"),
            orFineTuned("(gpt-4o(-mini)?|gpt-4\\.1(-mini|-nano)?)" + DATE) + "|" + GPT_5_WITH_PARALLEL_TOOLS);

    /**
     * Azure OpenAI, where the name is that of a deployment: one called
     * like its model gets the model's parameters. Parallel tool calls:
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure">Azure's
     * model list</a>, which does not list them for GPT-4.1.
     */
    public static final ParameterSupport AZURE_OPENAI = openAiModels(
            NOT_REASONING + "|gpt-35-turbo(-\\d{4})?", "gpt-4o(-mini)?" + DATE + "|" + GPT_5_WITH_PARALLEL_TOOLS);

    /** The mock provider: OpenAI's fields, whatever the model is called. */
    public static final ParameterSupport MOCK = ANY_SERVER;

    /**
     * "If the chosen model doesn't support a request parameter, then the
     * parameter is ignored": <a href="https://openrouter.ai/docs/api/reference/overview">API overview</a>.
     */
    static final ParameterSupport OPENROUTER = ParameterSupport.ignoring();

    static final ParameterSupport MISTRAL = ParameterSupport.ignoring(RequestParameter.LOGIT_BIAS);

    static final ParameterSupport DEEPSEEK = ParameterSupport.ignoring(
            RequestParameter.TOP_K, RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY,
            RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS);

    /** Models: xAI's <a href="https://docs.grok.com/docs/models">model list</a>; those that reason reject {@code stop}. */
    static final ParameterSupport XAI = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
            .sendingOnlyTo(Pattern.compile("grok-4\\.([3567](-latest)?|20-0309-(non-)?reasoning)"), RequestParameter.PARALLEL_TOOL_CALLS)
            .neverSendingTo(Pattern.compile("grok-4\\.([3567](-latest)?|20-0309-reasoning)"), RequestParameter.STOP);

    static final ParameterSupport TOGETHER = ParameterSupport.ignoring(RequestParameter.PARALLEL_TOOL_CALLS)
            .withTemperatureAtMost(1);

    /** Models: the parallel column in Groq's <a href="https://console.groq.com/docs/tool-use/overview">tool use guide</a>. */
    static final ParameterSupport GROQ = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
            .sendingOnlyTo(Pattern.compile("qwen/qwen3\\.8-27b|minimaxai/minimax-m2\\.7|meta-models/muse-spark-open"
                    + "|llama-3\\.3-70b-versatile|llama-3\\.1-8b-instant"), RequestParameter.PARALLEL_TOOL_CALLS);

    static final ParameterSupport COHERE = ParameterSupport.ignoring(
                    RequestParameter.TOP_K, RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)
            .withPenaltiesAtMost(1)
            .alsoMapping(RequestParameter.TOP_P, OpenAiParameters::withCohereTopP)
            .alsoIgnoring(OpenAiParameters::negativePenalties);

    private static final double COHERE_LOWEST_TOP_P = 0.01;
    private static final double COHERE_HIGHEST_TOP_P = 0.99;

    private OpenAiParameters() {
    }

    /**
     * The reasoning models answer 400 to parameters they do not support:
     * see "Unsupported parameters" in
     * <a href="https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning">Azure's reasoning
     * guide</a>.
     */
    private static ParameterSupport openAiModels(String withPenalties, String withParallelTools) {
        return ANY_SERVER
                .sendingOnlyTo(Pattern.compile(withPenalties),
                        RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS)
                .sendingOnlyTo(Pattern.compile(withParallelTools), RequestParameter.PARALLEL_TOOL_CALLS)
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
