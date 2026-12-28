package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.providers.DocumentedParameters.Naming;
import com.aether.gateway.providers.DocumentedParameters.Row;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The list of what is newly sent, written out a second time. Adding a
 * model means changing it here too, with the page that says the model
 * takes the parameter.
 */
class DocumentedParametersTest {

    private static final String EXPECTED = """
            openai :: frequency_penalty presence_penalty logit_bias
              (gpt-4o|gpt-4o-mini|gpt-4\\.1|gpt-4\\.1-mini|gpt-4\\.1-nano|gpt-4-turbo)(-\\d{4}-\\d{2}-\\d{2})?|ft:(gpt-4o|gpt-4o-mini|gpt-4\\.1|gpt-4\\.1-mini|gpt-4\\.1-nano|gpt-4-turbo)(-\\d{4}-\\d{2}-\\d{2})?:.+
              https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create
            openai :: frequency_penalty presence_penalty logit_bias
              (gpt-4|gpt-3\\.5-turbo)(-\\d{4})?|ft:(gpt-4|gpt-3\\.5-turbo)(-\\d{4})?:.+
              https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create
            openai :: parallel_tool_calls
              (gpt-4o|gpt-4o-mini|gpt-4\\.1|gpt-4\\.1-mini|gpt-4\\.1-nano)(-\\d{4}-\\d{2}-\\d{2})?|ft:(gpt-4o|gpt-4o-mini|gpt-4\\.1|gpt-4\\.1-mini|gpt-4\\.1-nano)(-\\d{4}-\\d{2}-\\d{2})?:.+
              https://developers.openai.com/api/docs/guides/function-calling
              https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide
            openai :: parallel_tool_calls
              (gpt-5|gpt-5-mini|gpt-5-nano|gpt-5\\.1|gpt-5\\.2|gpt-5\\.4|gpt-5\\.4-nano|gpt-5\\.5|gpt-5\\.6-sol|gpt-5\\.6-terra|gpt-5\\.6-luna)(-\\d{4}-\\d{2}-\\d{2})?
              https://developers.openai.com/api/docs/guides/function-calling
              https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning
            azure-openai :: frequency_penalty presence_penalty logit_bias
              (gpt-4o|gpt-4o-mini|gpt-4\\.1|gpt-4\\.1-mini|gpt-4\\.1-nano|gpt-4-turbo)(-\\d{4}-\\d{2}-\\d{2})?
              https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat
              https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning
            azure-openai :: frequency_penalty presence_penalty logit_bias
              (gpt-4|gpt-35-turbo)(-\\d{4})?
              https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat
              https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning
            azure-openai :: parallel_tool_calls
              (gpt-4o|gpt-4o-mini)(-\\d{4}-\\d{2}-\\d{2})?
              https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure
            azure-openai :: parallel_tool_calls
              (gpt-5|gpt-5-mini|gpt-5-nano|gpt-5\\.1|gpt-5\\.2|gpt-5\\.4|gpt-5\\.4-nano|gpt-5\\.5|gpt-5\\.6-sol|gpt-5\\.6-terra|gpt-5\\.6-luna)(-\\d{4}-\\d{2}-\\d{2})?
              https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning
            anthropic bedrock vertex :: parallel_tool_calls
              (([a-z]+\\.)?anthropic\\.)?(claude-fable-5|claude-fable-5-1|claude-fable-5-2|claude-mythos-5|claude-mythos-5-1|claude-mythos-5-2|claude-mythos-preview|claude-opus-4-5|claude-opus-4-6|claude-opus-4-7|claude-opus-4-8|claude-opus-5|claude-opus-5-5|claude-opus-5-6|claude-sonnet-4-6|claude-sonnet-5|claude-sonnet-5-5|claude-sonnet-5-6|claude-haiku-4-5|claude-haiku-5-5)([-@]\\d{8}|@default)?(-v\\d+(:\\d+)?)?
              https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use
            xai :: parallel_tool_calls
              (grok-4\\.3|grok-4\\.5|grok-4\\.6|grok-4\\.7)(-latest)?
              https://docs.grok.com/docs/guides/function-calling
              https://docs.grok.com/docs/models
            xai :: parallel_tool_calls
              (grok-4\\.20-0309-reasoning|grok-4\\.20-0309-non-reasoning)
              https://docs.grok.com/docs/guides/function-calling
              https://docs.grok.com/docs/models
            groq :: parallel_tool_calls
              (qwen/qwen3\\.8-27b|minimaxai/minimax-m2\\.7|meta-models/muse-spark-open|llama-3\\.3-70b-versatile|llama-3\\.1-8b-instant)
              https://console.groq.com/docs/tool-use/overview
            openrouter :: top_k frequency_penalty presence_penalty logit_bias parallel_tool_calls
              (?s).*
              https://openrouter.ai/docs/api/reference/parameters
              https://openrouter.ai/docs/api/reference/overview
            mistral :: top_k frequency_penalty presence_penalty parallel_tool_calls
              (?s).*
              https://docs.mistral.ai/api/endpoint/chat
            together :: top_k frequency_penalty presence_penalty logit_bias
              (?s).*
              https://docs.together.ai/reference/chat-completions-1
            cohere :: frequency_penalty presence_penalty
              (?s).*
              https://docs.cohere.com/reference/chat
            """;

    private static final Map<Naming, List<String>> SPELLINGS = Map.of(
            Naming.EXACT, List.of("%s"),
            Naming.DATED, List.of("%s", "%s-2025-08-07"),
            Naming.DATED_OR_TUNED, List.of("%s", "%s-2025-08-07", "ft:%s:my-org::id", "ft:%s-2025-08-07:my-org:name:id"),
            Naming.SNAPSHOT, List.of("%s", "%s-0613"),
            Naming.SNAPSHOT_OR_TUNED, List.of("%s", "%s-0613", "ft:%s:my-org::id", "ft:%s-0613:my-org::id"),
            Naming.LATEST, List.of("%s", "%s-latest"),
            Naming.CLAUDE, List.of("%s", "%s-20260401", "%s@20260401", "%s@default", "anthropic.%s-v1:0", "us.anthropic.%s-20260401-v1:0"),
            Naming.EVERY_MODEL, List.of("a-model", "vendor/model:free", "x\ny"));

    private static final List<String> NEAR_MISSES = List.of("x%s", "my-%s", "openai/%s", "models/%s", "ft:%s", "%sx", "%s-fast", "%s-bogus", "%s-preview",
            "%s-chat", "%s-chat-latest", "%s-202", "%s-2025-08", "%s-2025-08-07-x", "%s:latest", "%s ", " %s", "%s\n", "%s.9", "%s9");

    static List<Row> rows() {
        return DocumentedParameters.ROWS;
    }

    @Test
    void theListIsTheOneWrittenOutHere() {
        assertThat(rows().stream().map(DocumentedParametersTest::written).collect(Collectors.joining())).isEqualTo(EXPECTED);
    }

    private static String written(Row row) {
        return String.join(" ", new TreeSet<>(row.types())) + " :: " + String.join(" ", names(row)) + "\n  " + row.pattern() + "\n"
                + row.sources().stream().map(source -> "  " + source + "\n").collect(Collectors.joining());
    }

    /** In the order of the table in the API guide. */
    private static List<String> names(Row row) {
        return RequestParameter.wireNames(row.parameters());
    }

    @ParameterizedTest
    @MethodSource("rows")
    void everySpellingOfItsModelsIsSentItsParameters(Row row) {
        assertThat(models(row)).allSatisfy(model -> assertThat(SPELLINGS.get(row.naming())).allSatisfy(spelling ->
                assertThat(row.types()).allSatisfy(type ->
                        assertThat(ignored(type, spelling.formatted(model))).as(spelling.formatted(model)).doesNotContainAnyElementsOf(row.parameters()))));
    }

    @ParameterizedTest
    @MethodSource("rows")
    void aNameThatOnlyResemblesOneOfItsModelsIsNot(Row row) {
        if (row.naming() == Naming.EVERY_MODEL) {
            return;
        }
        assertThat(row.models()).allSatisfy(model -> assertThat(NEAR_MISSES).allSatisfy(nearMiss ->
                assertThat(row.types()).allSatisfy(type ->
                        assertThat(ignored(type, nearMiss.formatted(model))).as(nearMiss.formatted(model)).containsAll(row.parameters()))));
    }

    private static List<String> models(Row row) {
        return row.naming() == Naming.EVERY_MODEL ? List.of("") : row.models();
    }

    private static Set<RequestParameter> ignored(String type, String model) {
        var request = new ChatCompletionRequest(model,
                List.of(new ChatMessage("user", "hi")), false, null, ParameterContractTest.TOOLS);
        var asked = request.withOptions(GenerationOptions.NONE.withFrequencyPenalty(0.5).withPresencePenalty(0.5)
                .withLogitBias(Map.of("1", 5)).withParallelToolCalls(false).withTopK(5));
        var fixture = UpstreamFailureFixtures.all().stream().filter(candidate -> candidate.type().equals(type)).findFirst().orElseThrow();
        return WireCapture.adapter(fixture, "http://unused.test").ignoredParameters(asked);
    }

    @Test
    void theTableInTheApiGuideIsTheSameList() throws IOException {
        List<String> guide = Files.readString(ParameterContractTest.guide()).lines()
                .dropWhile(line -> !line.equals("<!-- documented-parameters -->")).skip(3)
                .takeWhile(line -> line.startsWith("|")).toList();

        assertThat(guide.stream().map(DocumentedParametersTest::published)).containsExactlyElementsOf(
                rows().stream().map(row -> List.of(new TreeSet<>(row.types()), new TreeSet<>(names(row)), new TreeSet<>(row.models()),
                        new TreeSet<>(row.sources()))).toList());
    }

    private static List<TreeSet<String>> published(String line) {
        String[] cells = line.split(" \\| ");
        return List.of(all("`([^`]+)`", cells[0]), all("`([^`]+)`", cells[1]), all("`([^`]+)`", cells[2]), all("\\]\\(([^)]+)\\)", cells[3]));
    }

    private static TreeSet<String> all(String pattern, String text) {
        return Pattern.compile(pattern).matcher(text).results().map((MatchResult match) -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));
    }
}
