package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;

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
 * nothing was sent and the adapter reports the parameter. A parameter that
 * is neither sent nor reported shows up as {@code LOST}.
 *
 * <p>A provider type added to {@link BuiltInProviderTypes}, or a parameter
 * added to {@link RequestParameter}, fails this test until the table says
 * what becomes of it.
 */
class ParameterContractTest {

    private static final String IGNORED = "ignored";

    private static final String EXPECTED = """
            type                       | temperature | top_p | top_k | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls
            openai                     | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls
            openai-compatible          | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls
            azure-openai               | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls
            openrouter                 | temperature | top_p | top_k | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls
            mistral                    | temperature | top_p | top_k | max_tokens | stop | random_seed | frequency_penalty | presence_penalty | ignored | parallel_tool_calls
            deepseek                   | temperature | top_p | ignored | max_tokens | stop | ignored | ignored | ignored | ignored | ignored
            xai                        | temperature | top_p | ignored | max_tokens | stop | seed | ignored | ignored | ignored | parallel_tool_calls
            together                   | temperature | top_p | top_k | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | ignored
            groq                       | temperature | top_p | ignored | max_tokens | stop | seed | ignored | ignored | ignored | parallel_tool_calls
            cohere                     | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | ignored | ignored
            ollama                     | options.temperature | options.top_p | options.top_k | options.num_predict | options.stop | options.seed | options.frequency_penalty | options.presence_penalty | ignored | ignored
            gemini                     | generationConfig.temperature | generationConfig.topP | generationConfig.topK | generationConfig.maxOutputTokens | generationConfig.stopSequences | generationConfig.seed | generationConfig.frequencyPenalty | generationConfig.presencePenalty | ignored | ignored
            vertex (publisher: google) | generationConfig.temperature | generationConfig.topP | generationConfig.topK | generationConfig.maxOutputTokens | generationConfig.stopSequences | generationConfig.seed | generationConfig.frequencyPenalty | generationConfig.presencePenalty | ignored | ignored
            anthropic                  | temperature | top_p | top_k | max_tokens | stop_sequences | ignored | ignored | ignored | ignored | tool_choice.disable_parallel_tool_use tool_choice.type
            vertex                     | temperature | top_p | top_k | max_tokens | stop_sequences | ignored | ignored | ignored | ignored | tool_choice.disable_parallel_tool_use tool_choice.type
            bedrock                    | temperature | top_p | top_k | max_tokens | stop_sequences | ignored | ignored | ignored | ignored | tool_choice.disable_parallel_tool_use tool_choice.type
            bedrock-converse           | inferenceConfig.temperature | inferenceConfig.topP | ignored | inferenceConfig.maxTokens | inferenceConfig.stopSequences | ignored | ignored | ignored | ignored | ignored
            mock                       | temperature | top_p | ignored | max_tokens | stop | seed | frequency_penalty | presence_penalty | logit_bias | parallel_tool_calls
            echo                       | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored
            """;

    private static final ChatCompletionRequest BASE = new ChatCompletionRequest(UpstreamFailureFixtures.MODEL,
            List.of(new ChatMessage("user", "hi")), false, null,
            List.of("{\"type\":\"function\",\"function\":{\"name\":\"lookup\",\"parameters\":{\"type\":\"object\",\"properties\":{}}}}"));

    private static ChatCompletionRequest with(RequestParameter parameter) {
        GenerationOptions none = GenerationOptions.NONE;
        return switch (parameter) {
            case TEMPERATURE -> BASE.withTemperature(0.4);
            case TOP_P -> BASE.withOptions(none.withTopP(0.8));
            case TOP_K -> BASE.withOptions(none.withTopK(40));
            case MAX_TOKENS -> BASE.withOptions(none.withMaxTokens(64));
            case STOP -> BASE.withOptions(none.withStop(List.of("END")));
            case SEED -> BASE.withOptions(none.withSeed(7L));
            case FREQUENCY_PENALTY -> BASE.withOptions(none.withFrequencyPenalty(0.5));
            case PRESENCE_PENALTY -> BASE.withOptions(none.withPresencePenalty(0.25));
            case LOGIT_BIAS -> BASE.withOptions(none.withLogitBias(Map.of("42", -50)));
            case PARALLEL_TOOL_CALLS -> BASE.withOptions(none.withParallelToolCalls(false));
        };
    }

    private static final Map<RequestParameter, String> VALUE_ON_THE_WIRE = Map.of(
            RequestParameter.TEMPERATURE, "0.4", RequestParameter.TOP_P, "0.8", RequestParameter.TOP_K, "40",
            RequestParameter.MAX_TOKENS, "64", RequestParameter.STOP, "[\"END\"]", RequestParameter.SEED, "7",
            RequestParameter.FREQUENCY_PENALTY, "0.5", RequestParameter.PRESENCE_PENALTY, "0.25",
            RequestParameter.LOGIT_BIAS, "{\"42\":-50}", RequestParameter.PARALLEL_TOOL_CALLS, "false");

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

    private static List<String> row(Fixture fixture, BiFunction<Fixture, ChatCompletionRequest, JsonNode> send) {
        Map<String, String> without = WireCapture.leaves(send.apply(fixture, BASE));
        return Arrays.stream(RequestParameter.values()).map(parameter -> cell(fixture, parameter, without, send)).toList();
    }

    private static String cell(Fixture fixture, RequestParameter parameter, Map<String, String> without,
                               BiFunction<Fixture, ChatCompletionRequest, JsonNode> send) {
        TreeMap<String, String> sent = WireCapture.leaves(send.apply(fixture, with(parameter)));
        sent.entrySet().removeIf(field -> field.getValue().equals(without.get(field.getKey())));
        Set<RequestParameter> reported = WireCapture.adapter(fixture, "http://unused.test").ignoredParameters(with(parameter));
        if (sent.isEmpty()) {
            return reported.equals(Set.of(parameter)) ? IGNORED : "LOST, reported " + reported;
        }
        if (!reported.isEmpty()) {
            return "sent as " + sent + " but reported as ignored";
        }
        String fields = String.join(" ", sent.keySet());
        boolean inverted = fields.contains("disable_parallel_tool_use");
        assertThat(sent.values()).contains(inverted ? "true" : VALUE_ON_THE_WIRE.get(parameter));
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
