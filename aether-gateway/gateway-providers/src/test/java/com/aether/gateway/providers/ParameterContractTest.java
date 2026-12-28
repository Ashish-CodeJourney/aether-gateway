package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One table of request parameters against every built-in provider type.
 * Each cell sends one parameter through the type's real adapter to a stub
 * server and says where the provider received it, or {@code ignored} when
 * it was left out and the adapter reports the parameter. A parameter that
 * is neither sent nor reported shows up as {@code LOST}.
 *
 * <p>A provider type added to {@link BuiltInProviderTypes}, or a parameter
 * added to {@link RequestParameter}, fails this test until the table says
 * what becomes of it.
 */
class ParameterContractTest {

    private static final String IGNORED = "ignored";
    /** Nothing was sent and the caller was told why: only for what an earlier decision made an error. */
    private static final String REFUSED = "refused";

    private static final String EXPECTED = """
            type                       | temperature | top_p | top_k | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls | reasoning_effort
            openai                     | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls | reasoning_effort
            openai-compatible          | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls | reasoning_effort
            azure-openai               | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls | reasoning_effort
            openrouter                 | temperature | top_p | top_k | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls | reasoning_effort
            mistral                    | temperature | top_p | top_k | max_tokens | stop | random_seed | frequency_penalty | presence_penalty | ignored | parallel_tool_calls | reasoning_effort
            deepseek                   | temperature | top_p | ignored | max_tokens | stop | ignored | ignored | ignored | ignored | ignored | reasoning_effort
            xai                        | temperature | top_p | ignored | max_tokens | stop | seed | ignored | ignored | ignored | parallel_tool_calls | reasoning_effort
            together                   | temperature | top_p | top_k | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | ignored | reasoning_effort
            groq                       | temperature | top_p | ignored | max_tokens | stop | seed | ignored | ignored | ignored | parallel_tool_calls | reasoning_effort
            cohere                     | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | ignored | ignored | reasoning_effort
            ollama                     | options.temperature | options.top_p | options.top_k | options.num_predict | options.stop | options.seed | options.frequency_penalty | options.presence_penalty | ignored | ignored | ignored
            gemini                     | generationConfig.temperature | generationConfig.topP | generationConfig.topK | generationConfig.maxOutputTokens | generationConfig.stopSequences | generationConfig.seed | ignored | ignored | ignored | ignored | generationConfig.thinkingConfig.includeThoughts generationConfig.thinkingConfig.thinkingBudget
            vertex (publisher: google) | generationConfig.temperature | generationConfig.topP | generationConfig.topK | generationConfig.maxOutputTokens | generationConfig.stopSequences | generationConfig.seed | generationConfig.frequencyPenalty | generationConfig.presencePenalty | ignored | ignored | generationConfig.thinkingConfig.includeThoughts generationConfig.thinkingConfig.thinkingBudget
            anthropic                  | temperature | top_p | top_k | max_tokens | stop_sequences | ignored | ignored | ignored | ignored | tool_choice.disable_parallel_tool_use tool_choice.type | max_tokens thinking.budget_tokens thinking.type
            vertex                     | temperature | top_p | top_k | max_tokens | stop_sequences | ignored | ignored | ignored | ignored | tool_choice.disable_parallel_tool_use tool_choice.type | max_tokens thinking.budget_tokens thinking.type
            bedrock                    | temperature | top_p | top_k | max_tokens | stop_sequences | ignored | ignored | ignored | ignored | tool_choice.disable_parallel_tool_use tool_choice.type | max_tokens thinking.budget_tokens thinking.type
            bedrock-converse           | inferenceConfig.temperature | inferenceConfig.topP | ignored | inferenceConfig.maxTokens | inferenceConfig.stopSequences | ignored | ignored | ignored | ignored | ignored | refused
            mock                       | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls | reasoning_effort
            echo                       | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored
            """;

    /** Where a parameter only goes to models documented as taking it: one that takes all the type's models can. */
    private static final Map<String, String> DOCUMENTED_MODELS = Map.of(
            "openai", "gpt-4o", "azure-openai", "gpt-4o", "vertex (publisher: google)", "gemini-3.1-pro-preview",
            "anthropic", "claude-opus-5-6", "bedrock", "claude-opus-5-6", "vertex", "claude-opus-5-6", "xai", "grok-4.7",
            "groq", "llama-3.3-70b-versatile");

    static final List<String> TOOLS =
            List.of("{\"type\":\"function\",\"function\":{\"name\":\"lookup\",\"parameters\":{\"type\":\"object\",\"properties\":{}}}}");

    private static final ChatCompletionRequest BASE = new ChatCompletionRequest(UpstreamFailureFixtures.MODEL,
            List.of(new ChatMessage("user", "hi")), false, null, TOOLS);

    private static ChatCompletionRequest with(RequestParameter parameter) {
        return with(BASE, parameter);
    }

    static ChatCompletionRequest with(ChatCompletionRequest base, RequestParameter parameter) {
        GenerationOptions none = GenerationOptions.NONE;
        return switch (parameter) {
            case TEMPERATURE -> base.withTemperature(0.4);
            case TOP_P -> base.withOptions(none.withTopP(0.8));
            case TOP_K -> base.withOptions(none.withTopK(40));
            case MAX_TOKENS -> base.withOptions(none.withMaxTokens(64));
            case STOP -> base.withOptions(none.withStop(List.of("END")));
            case SEED -> base.withOptions(none.withSeed(7L));
            case FREQUENCY_PENALTY -> base.withOptions(none.withFrequencyPenalty(0.5));
            case PRESENCE_PENALTY -> base.withOptions(none.withPresencePenalty(0.25));
            case LOGIT_BIAS -> base.withOptions(none.withLogitBias(Map.of("42", -50)));
            case PARALLEL_TOOL_CALLS -> base.withOptions(none.withParallelToolCalls(false));
            case REASONING_EFFORT -> base.withThinking(new ThinkingConfig(16_384));
        };
    }

    /** The value as the providers write it; two of them have a form of their own. */
    private static final Map<RequestParameter, List<String>> VALUES_ON_THE_WIRE = Map.ofEntries(
            Map.entry(RequestParameter.TEMPERATURE, List.of("0.4")),
            Map.entry(RequestParameter.TOP_P, List.of("0.8")),
            Map.entry(RequestParameter.TOP_K, List.of("40")),
            Map.entry(RequestParameter.MAX_TOKENS, List.of("64")),
            Map.entry(RequestParameter.STOP, List.of("[\"END\"]")),
            Map.entry(RequestParameter.SEED, List.of("7")),
            Map.entry(RequestParameter.FREQUENCY_PENALTY, List.of("0.5")),
            Map.entry(RequestParameter.PRESENCE_PENALTY, List.of("0.25")),
            Map.entry(RequestParameter.LOGIT_BIAS, List.of("{\"42\":-50}")),
            Map.entry(RequestParameter.PARALLEL_TOOL_CALLS, List.of("false", "true")),
            Map.entry(RequestParameter.REASONING_EFFORT, List.of("\"high\"", "16384")));

    @TestFactory
    Stream<DynamicTest> everyProviderTypeSendsOrReportsEveryParameter() {
        Map<String, List<String>> expected = expected();
        return UpstreamFailureFixtures.all().stream().flatMap(fixture -> Stream.of(
                DynamicTest.dynamicTest(fixture + " chat",
                        () -> assertThat(row(fixture, WireCapture::chat)).isEqualTo(expected.get(fixture.type()))),
                DynamicTest.dynamicTest(fixture + " stream",
                        () -> assertThat(row(fixture, WireCapture::stream)).isEqualTo(expected.get(fixture.type())))));
    }

    @Test
    void echoSendsNothingAnywhereAndSaysSo() {
        var echo = new EchoProviderAdapter("echo");

        assertThat(expected().get("echo")).containsOnly(IGNORED);
        assertThat(RequestParameter.values()).allSatisfy(
                parameter -> assertThat(echo.ignoredParameters(with(parameter))).containsExactly(parameter));
    }

    @Test
    void theTableCoversEveryProviderTypeAndEveryParameter() {
        assertThat(expected().keySet()).containsAll(BuiltInProviderTypes.ALL);
        assertThat(cells(EXPECTED.lines().findFirst().orElseThrow()).stream().skip(1))
                .containsExactlyElementsOf(Arrays.stream(RequestParameter.values()).map(RequestParameter::wireName).toList());
    }

    @Test
    void theTableInTheApiGuideSaysTheSame() throws IOException {
        List<String> guide = Files.readString(guide()).lines()
                .dropWhile(line -> !line.equals("<!-- request-parameters -->")).skip(1)
                .takeWhile(line -> line.startsWith("|")).toList();
        Map<String, List<String>> published = guide.stream().skip(2).map(ParameterContractTest::guideCells)
                .collect(Collectors.toMap(List::getFirst, cells -> cells.subList(1, cells.size())));

        assertThat(guideCells(guide.getFirst()).stream().skip(1))
                .containsExactlyElementsOf(Arrays.stream(RequestParameter.values()).map(RequestParameter::wireName).toList());
        assertThat(published.keySet()).isEqualTo(expected().keySet());
        expected().forEach((type, cells) -> assertThat(published.get(type)).as(type).hasSameSizeAs(cells)
                .zipSatisfy(cells, (documented, actual) -> assertThat(actual.split(" ")).contains(documented)));
    }

    /** A row of the guide with its footnotes and code marks removed, and Vertex's publishers named as in the table above. */
    private static List<String> guideCells(String line) {
        String plain = line.replaceAll("\\[\\^[^]]+]", "").replace("`", "")
                .replace("vertex (publisher google)", "vertex (publisher: google)")
                .replace("vertex (publisher anthropic)", "vertex");
        return cells(plain.substring(1, plain.lastIndexOf('|')));
    }

    private static Path guide() {
        return Stream.iterate(Path.of("").toAbsolutePath(), directory -> directory != null, Path::getParent)
                .map(directory -> directory.resolve("docs/guides/api.md")).filter(Files::exists).findFirst().orElseThrow();
    }

    private static List<String> row(Fixture fixture, BiFunction<Fixture, ChatCompletionRequest, JsonNode> send) {
        ChatCompletionRequest documented = BASE.withModel(DOCUMENTED_MODELS.getOrDefault(fixture.type(), BASE.model()));
        return Arrays.stream(RequestParameter.values()).map(parameter -> {
            String anyModel = cell(fixture, parameter, BASE, send);
            return IGNORED.equals(anyModel) ? cell(fixture, parameter, documented, send) : anyModel;
        }).toList();
    }

    private static String cell(Fixture fixture, RequestParameter parameter, ChatCompletionRequest base,
                               BiFunction<Fixture, ChatCompletionRequest, JsonNode> send) {
        Map<String, String> without = WireCapture.leaves(send.apply(fixture, base));
        JsonNode body = send.apply(fixture, with(base, parameter));
        if (body == null) {
            return REFUSED;
        }
        TreeMap<String, String> sent = WireCapture.leaves(body);
        sent.entrySet().removeIf(field -> field.getValue().equals(without.get(field.getKey())));
        Set<RequestParameter> reported = WireCapture.adapter(fixture, "http://unused.test").ignoredParameters(with(base, parameter));
        if (sent.isEmpty()) {
            return reported.equals(Set.of(parameter)) ? IGNORED : "LOST, reported " + reported;
        }
        if (!reported.isEmpty()) {
            return "sent as " + sent + " but reported as ignored";
        }
        String fields = String.join(" ", sent.keySet());
        assertThat(sent.values()).containsAnyElementsOf(VALUES_ON_THE_WIRE.get(parameter));
        return fields;
    }

    private static Map<String, List<String>> expected() {
        return EXPECTED.lines().skip(1).map(ParameterContractTest::cells)
                .collect(Collectors.toMap(List::getFirst, cells -> cells.subList(1, cells.size()), (a, b) -> a, LinkedHashMap::new));
    }

    private static List<String> cells(String line) {
        return Arrays.stream(line.split("\\|")).map(String::strip).toList();
    }
}
