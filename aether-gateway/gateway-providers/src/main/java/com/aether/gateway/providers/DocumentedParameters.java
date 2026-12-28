package com.aether.gateway.providers;

import com.aether.gateway.core.domain.RequestParameter;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.aether.gateway.core.domain.RequestParameter.FREQUENCY_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.LOGIT_BIAS;
import static com.aether.gateway.core.domain.RequestParameter.PARALLEL_TOOL_CALLS;
import static com.aether.gateway.core.domain.RequestParameter.PRESENCE_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.TOP_K;

/**
 * Which models of the hosted providers are sent the parameters the
 * gateway did not always send, each with the page of the provider that
 * says the model takes them. A model that rejects a parameter fails the
 * whole request, so any other name goes on getting what it got before:
 * an alias, a model newer than this list, an Azure deployment.
 *
 * <p>A row needs a page that names the model, or one that documents the
 * parameter for the endpoint without a limit to some of its models. The
 * table in the API guide is this list.
 */
public final class DocumentedParameters {

    /** How a provider writes the name of a model, with {@code %s} for the names of a row. */
    public enum Naming {
        EXACT("%s"),
        DATED("%s(-\\d{4}-\\d{2}-\\d{2})?"),
        /** Also a model fine-tuned from it, such as {@code ft:gpt-4o:my-org::id}. */
        DATED_OR_TUNED("%1$s(-\\d{4}-\\d{2}-\\d{2})?|ft:%1$s(-\\d{4}-\\d{2}-\\d{2})?:.+"),
        /** {@code gpt-4-0613}. */
        SNAPSHOT("%s(-\\d{4})?"),
        SNAPSHOT_OR_TUNED("%1$s(-\\d{4})?|ft:%1$s(-\\d{4})?:.+"),
        LATEST("%s(-latest)?"),
        /**
         * With a date, with {@code @} and a date or {@code default} on
         * Vertex AI, and on Bedrock behind {@code anthropic.} or a region
         * and with a version.
         */
        CLAUDE("(([a-z]+\\.)?anthropic\\.)?%s([-@]\\d{8}|@default)?(-v\\d+(:\\d+)?)?"),
        /** The provider documents the parameter for the endpoint, without a limit to some models. */
        EVERY_MODEL("(?s).*");

        private final String shape;

        Naming(String shape) {
            this.shape = shape;
        }

        /** What a name has to match in full to be one of {@code models}. */
        Pattern of(List<String> models) {
            return of(models.stream().map(model -> model.replace(".", "\\.")).collect(Collectors.joining("|", "(", ")")));
        }

        /** The same for names given as a regular expression. */
        public Pattern of(String models) {
            return Pattern.compile(shape.formatted(models));
        }
    }

    /** {@code types} send {@code parameters} to {@code models}, because {@code sources} say so. */
    public record Row(Set<String> types, Set<RequestParameter> parameters, Naming naming, List<String> models, List<String> sources, Pattern pattern) {

        Row(Set<String> types, Set<RequestParameter> parameters, Naming naming, List<String> models, List<String> sources) {
            this(types, parameters, naming, models, sources, naming.of(models));
        }

        boolean covers(String type, String model) {
            return types.contains(type) && pattern.matcher(model).matches();
        }
    }

    private static final String OPENAI_CREATE = "https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create";
    private static final String OPENAI_TOOLS = "https://developers.openai.com/api/docs/guides/function-calling";
    private static final String OPENAI_GPT_4_1 = "https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide";
    private static final String AZURE_REASONING = "https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning";
    private static final String AZURE_CHAT = "https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat";
    private static final String AZURE_MODELS = "https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure";
    private static final String CLAUDE_TOOLS = "https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use";
    private static final String XAI_TOOLS = "https://docs.grok.com/docs/guides/function-calling";
    private static final String XAI_MODELS = "https://docs.grok.com/docs/models";
    private static final String GROQ_TOOLS = "https://console.groq.com/docs/tool-use/overview";
    private static final String OPENROUTER_PARAMETERS = "https://openrouter.ai/docs/api/reference/parameters";
    private static final String OPENROUTER_OVERVIEW = "https://openrouter.ai/docs/api/reference/overview";
    private static final String MISTRAL_CHAT = "https://docs.mistral.ai/api/endpoint/chat";
    private static final String TOGETHER_CHAT = "https://docs.together.ai/reference/chat-completions-1";
    private static final String COHERE_CHAT = "https://docs.cohere.com/reference/chat";

    private static final Set<RequestParameter> PENALTIES_AND_BIAS = Set.of(FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS);
    /** Azure's reasoning guide lists {@code gpt-5.4-mini} and the o-series as not making parallel calls, and GPT-6 takes no tools on this API. */
    private static final List<String> GPT_5_WITH_PARALLEL_CALLS = List.of(
            "gpt-5", "gpt-5-mini", "gpt-5-nano", "gpt-5.1", "gpt-5.2", "gpt-5.4", "gpt-5.4-nano", "gpt-5.5", "gpt-5.6-sol", "gpt-5.6-terra",
            "gpt-5.6-luna");

    public static final List<Row> ROWS = List.of(
            new Row(Set.of("openai"), PENALTIES_AND_BIAS, Naming.DATED_OR_TUNED,
                    List.of("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "gpt-4.1-nano", "gpt-4-turbo"), List.of(OPENAI_CREATE)),
            new Row(Set.of("openai"), PENALTIES_AND_BIAS, Naming.SNAPSHOT_OR_TUNED,
                    List.of("gpt-4", "gpt-3.5-turbo"), List.of(OPENAI_CREATE)),
            new Row(Set.of("openai"), Set.of(PARALLEL_TOOL_CALLS), Naming.DATED_OR_TUNED,
                    List.of("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "gpt-4.1-nano"), List.of(OPENAI_TOOLS, OPENAI_GPT_4_1)),
            new Row(Set.of("openai"), Set.of(PARALLEL_TOOL_CALLS), Naming.DATED, GPT_5_WITH_PARALLEL_CALLS, List.of(OPENAI_TOOLS, AZURE_REASONING)),
            new Row(Set.of("azure-openai"), PENALTIES_AND_BIAS, Naming.DATED,
                    List.of("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "gpt-4.1-nano", "gpt-4-turbo"), List.of(AZURE_CHAT, AZURE_REASONING)),
            new Row(Set.of("azure-openai"), PENALTIES_AND_BIAS, Naming.SNAPSHOT,
                    List.of("gpt-4", "gpt-35-turbo"), List.of(AZURE_CHAT, AZURE_REASONING)),
            new Row(Set.of("azure-openai"), Set.of(PARALLEL_TOOL_CALLS), Naming.DATED,
                    List.of("gpt-4o", "gpt-4o-mini"), List.of(AZURE_MODELS)),
            new Row(Set.of("azure-openai"), Set.of(PARALLEL_TOOL_CALLS), Naming.DATED, GPT_5_WITH_PARALLEL_CALLS, List.of(AZURE_REASONING)),
            new Row(Set.of("anthropic", "bedrock", "vertex"), Set.of(PARALLEL_TOOL_CALLS), Naming.CLAUDE, List.of(
                    "claude-fable-5", "claude-fable-5-1", "claude-fable-5-2", "claude-mythos-5", "claude-mythos-5-1", "claude-mythos-5-2",
                    "claude-mythos-preview", "claude-opus-4-5", "claude-opus-4-6", "claude-opus-4-7", "claude-opus-4-8", "claude-opus-5",
                    "claude-opus-5-5", "claude-opus-5-6", "claude-sonnet-4-6", "claude-sonnet-5", "claude-sonnet-5-5", "claude-sonnet-5-6",
                    "claude-haiku-4-5", "claude-haiku-5-5"),
                    List.of(CLAUDE_TOOLS)),
            new Row(Set.of("xai"), Set.of(PARALLEL_TOOL_CALLS), Naming.LATEST,
                    List.of("grok-4.3", "grok-4.5", "grok-4.6", "grok-4.7"), List.of(XAI_TOOLS, XAI_MODELS)),
            new Row(Set.of("xai"), Set.of(PARALLEL_TOOL_CALLS), Naming.EXACT,
                    List.of("grok-4.20-0309-reasoning", "grok-4.20-0309-non-reasoning"), List.of(XAI_TOOLS, XAI_MODELS)),
            new Row(Set.of("groq"), Set.of(PARALLEL_TOOL_CALLS), Naming.EXACT, List.of(
                    "qwen/qwen3.8-27b", "minimaxai/minimax-m2.7", "meta-models/muse-spark-open", "llama-3.3-70b-versatile",
                    "llama-3.1-8b-instant"),
                    List.of(GROQ_TOOLS)),
            new Row(Set.of("openrouter"),
                    Set.of(TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS, PARALLEL_TOOL_CALLS),
                    Naming.EVERY_MODEL, List.of(), List.of(OPENROUTER_PARAMETERS, OPENROUTER_OVERVIEW)),
            new Row(Set.of("mistral"), Set.of(TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY, PARALLEL_TOOL_CALLS),
                    Naming.EVERY_MODEL, List.of(), List.of(MISTRAL_CHAT)),
            new Row(Set.of("together"), Set.of(TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS),
                    Naming.EVERY_MODEL, List.of(), List.of(TOGETHER_CHAT)),
            new Row(Set.of("cohere"), Set.of(FREQUENCY_PENALTY, PRESENCE_PENALTY),
                    Naming.EVERY_MODEL, List.of(), List.of(COHERE_CHAT)));

    private DocumentedParameters() {
    }

    /** The parameters {@code model} is documented to take on a provider of {@code type}, of those that need it. */
    public static Set<RequestParameter> takenBy(String type, String model) {
        Set<RequestParameter> taken = EnumSet.noneOf(RequestParameter.class);
        ROWS.stream().filter(row -> row.covers(type, model)).map(Row::parameters).forEach(taken::addAll);
        return taken;
    }
}
