package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aether.gateway.core.domain.RequestParameter.FREQUENCY_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.LOGIT_BIAS;
import static com.aether.gateway.core.domain.RequestParameter.PRESENCE_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.STOP;
import static com.aether.gateway.core.domain.RequestParameter.TEMPERATURE;
import static com.aether.gateway.core.domain.RequestParameter.TOP_K;
import static com.aether.gateway.core.domain.RequestParameter.TOP_P;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a provider documents a narrower range than the chat completions
 * API, the value is mapped into it; where it documents that a model
 * rejects a parameter, the parameter is left out for that model and
 * reported.
 */
class ParameterRangesAndModelsTest {

    private static final GenerationOptions NONE = GenerationOptions.NONE;

    private static ChatCompletionRequest request(String model, Double temperature, GenerationOptions options) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), false, temperature, null, null, null, options);
    }

    private static ChatCompletionRequest thinking(ChatCompletionRequest r) {
        return new ChatCompletionRequest(r.model(), r.messages(), false, r.temperature(), null, null, new ThinkingConfig(2048), r.options());
    }

    private static Fixture type(String type) {
        return UpstreamFailureFixtures.all().stream().filter(f -> f.type().equals(type)).findFirst().orElseThrow();
    }

    private static Set<RequestParameter> ignored(String type, ChatCompletionRequest request) {
        return WireCapture.adapter(type(type), "http://unused.test").ignoredParameters(request);
    }

    private static JsonNode sent(String type, ChatCompletionRequest request) {
        return WireCapture.chat(type(type), request);
    }

    @ParameterizedTest
    @CsvSource({
            "anthropic, temperature, 1.0", "bedrock, temperature, 1.0", "vertex, temperature, 1.0",
            "bedrock-converse, inferenceConfig.temperature, 1.0", "together, temperature, 1.0",
            "openai, temperature, 1.7", "gemini, generationConfig.temperature, 1.7", "ollama, options.temperature, 1.7"})
    void aTemperatureAboveTheProvidersMaximumIsSentAsThatMaximum(String type, String field, String expected) {
        ChatCompletionRequest hot = request("test-model", 1.7, NONE);

        assertThat(WireCapture.leaves(sent(type, hot))).containsEntry(field, expected);
        assertThat(ignored(type, hot)).isEmpty();
    }

    @Test
    void aPenaltyOfTwoIsSentJustBelowGeminisOpenUpperBound() {
        JsonNode config = sent("vertex (publisher: google)", request("gemini-3.1-pro-preview", null, NONE.withFrequencyPenalty(2.0).withPresencePenalty(-2.0)))
                .path("generationConfig");

        assertThat(config.path("frequencyPenalty").asDouble()).isEqualTo(1.99);
        assertThat(config.path("presencePenalty").asDouble()).isEqualTo(-2.0);
    }

    @Test
    void coherePenaltiesAreCappedAtOneAndANegativeOneIsIgnored() {
        ChatCompletionRequest request = request("command-a", null, NONE.withFrequencyPenalty(1.5).withPresencePenalty(-0.5));

        assertThat(sent("cohere", request).path("frequency_penalty").asDouble()).isEqualTo(1.0);
        assertThat(sent("cohere", request).has("presence_penalty")).isFalse();
        assertThat(ignored("cohere", request)).containsExactly(PRESENCE_PENALTY);
    }

    @ParameterizedTest
    @CsvSource({"0.0, 0.01", "1.0, 0.99", "0.5, 0.5"})
    void cohereTopPIsKeptInsideItsRange(double asked, double expected) {
        assertThat(sent("cohere", request("command-a", null, NONE.withTopP(asked))).path("top_p").asDouble()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude-opus-4-7", "claude-haiku-5-5", "claude-sonnet-5", "claude-mythos-preview",
            "anthropic.claude-opus-5-5-v1:0", "claude-opus-4-8@20260401"})
    void claudeModelsThatRejectSamplingParametersAreSentNone(String model) {
        ChatCompletionRequest request = request(model, 0.3, NONE.withTopP(0.9).withTopK(40).withMaxTokens(64));

        JsonNode body = sent("anthropic", request);

        assertThat(body.has("temperature") || body.has("top_p") || body.has("top_k")).isFalse();
        assertThat(body.path("max_tokens").asInt()).isEqualTo(64);
        assertThat(ignored("anthropic", request)).containsExactlyInAnyOrder(TEMPERATURE, TOP_P, TOP_K);
        assertThat(ignored("bedrock-converse", request)).containsExactlyInAnyOrder(TEMPERATURE, TOP_P, TOP_K);
        assertThat(sent("bedrock-converse", request).path("inferenceConfig").propertyNames()).containsExactly("maxTokens");
    }

    @ParameterizedTest
    @CsvSource({"anthropic, claude-opus-5-5, 1.7, 0.8", "bedrock-converse, claude-opus-5-5, 1.7, 0.8", "anthropic, claude-opus-5-5, 1.7, 0.995"})
    void aTemperatureTheModelDoesNotTakeIsReportedWhateverItsValue(String type, String model, double temperature, double topP) {
        ChatCompletionRequest request = request(model, temperature, NONE.withTopP(topP));

        assertThat(WireCapture.leaves(sent(type, request)).keySet()).noneMatch(field -> field.contains("temperature") || field.contains("top"));
        assertThat(ignored(type, request)).containsExactlyInAnyOrder(TEMPERATURE, TOP_P);
        assertThat(ignored(type, thinking(request("claude-sonnet-4-5", temperature, NONE)))).contains(TEMPERATURE);
    }

    @ParameterizedTest
    @CsvSource({"anthropic, test-model", "bedrock, test-model", "vertex, test-model", "bedrock-converse, test-model", "together, test-model"})
    void aStrictRequestCountsATemperatureTheProviderWouldLowerAsIgnored(String type, String model) {
        ChatCompletionRequest strict = request(model, 1.7, NONE.withStrict(true));

        assertThat(ignored(type, strict)).containsExactly(TEMPERATURE);
        assertThat(ignored(type, strict.withTemperature(0.7))).isEmpty();
        assertThat(ignored(type, strict.withOptions(NONE))).isEmpty();
    }

    @Test
    void aStrictRequestCountsEveryValueCohereOrGeminiWouldChange() {
        GenerationOptions options = NONE.withFrequencyPenalty(1.5).withPresencePenalty(0.5).withTopP(1.0).withStrict(true);

        assertThat(ignored("cohere", request("command-a", null, options))).containsExactlyInAnyOrder(FREQUENCY_PENALTY, TOP_P);
        assertThat(ignored("cohere", request("command-a", null, options.withStrict(false)))).isEmpty();
        assertThat(ignored("vertex (publisher: google)", request("gemini-3.1-pro-preview", null, options.withFrequencyPenalty(2.0))))
                .containsExactly(FREQUENCY_PENALTY);
    }

    @ParameterizedTest
    @CsvSource({"openai, o3, 1.0, 1.0", "azure-openai, gpt-5, 1.0, 1.0", "openai, gpt-5.4, 1.0, 1.0",
            "gemini, gemini-3.6-flash, 1.0, 0.95", "vertex (publisher: google), gemini-3.5-flash-lite, 1.0, 0.95"})
    void theDefaultOfAModelThatTakesNoSamplingIsLeftOutWithoutAReport(String type, String model, double temperature, double topP) {
        ChatCompletionRequest request = thinking(request(model, temperature, NONE.withTopP(topP).withStrict(true)));

        assertThat(WireCapture.leaves(sent(type, request)).keySet()).noneMatch(field -> field.contains("temperature") || field.contains("top"));
        assertThat(ignored(type, request)).isEmpty();
    }

    private static ChatCompletionRequest withExplicitDefaults(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), false, null, ParameterContractTest.TOOLS)
                .withOptions(NONE.withFrequencyPenalty(0.0).withPresencePenalty(-0.0).withParallelToolCalls(true).withLogitBias(Map.of("42", 0)));
    }

    /** The server's or the model's own default can be another one: a caller that writes the value down wants it. */
    @ParameterizedTest
    @CsvSource({"openai, gpt-4o", "azure-openai, gpt-4o", "openai-compatible, llama-3", "mock, m"})
    void anExplicitDefaultIsSentToAModelThatTakesTheParameter(String type, String model) {
        assertThat(WireCapture.leaves(sent(type, withExplicitDefaults(model)))).containsEntry("frequency_penalty", "0.0")
                .containsEntry("presence_penalty", "-0.0").containsEntry("parallel_tool_calls", "true").containsEntry("logit_bias", "{\"42\":0}");
        assertThat(ignored(type, withExplicitDefaults(model))).isEmpty();
    }

    @Test
    void anExplicitDefaultIsSentUnderAProvidersOwnNameToo() {
        assertThat(WireCapture.leaves(sent("ollama", withExplicitDefaults("llama3")))).containsEntry("options.frequency_penalty", "0.0");
        assertThat(WireCapture.leaves(sent("anthropic", withExplicitDefaults("claude-opus-5-6"))))
                .containsEntry("tool_choice.disable_parallel_tool_use", "false").containsEntry("tool_choice.type", "\"auto\"");
    }

    @ParameterizedTest
    @CsvSource({"openai, o3", "openai, gpt-5.4-mini", "azure-openai, prod-chat", "gemini, gemini-2.5-pro", "deepseek, deepseek-chat",
            "anthropic, claude-3-5-sonnet-latest", "groq, openai/gpt-oss-120b", "xai, grok-3"})
    void anExplicitDefaultIsLeftOutWithoutAReportWhereTheModelDoesNotTakeTheParameter(String type, String model) {
        ChatCompletionRequest defaults = withExplicitDefaults(model);

        assertThat(sent(type, defaults)).isEqualTo(sent(type, defaults.withOptions(NONE)));
        assertThat(ignored(type, defaults.withOptions(defaults.options().withStrict(true)))).isEmpty();
    }

    @Test
    void theirDefaultTemperatureIsLeftOutWithoutAReport() {
        ChatCompletionRequest request = request("claude-opus-5-5", 1.0, NONE);

        assertThat(sent("anthropic", request).has("temperature")).isFalse();
        assertThat(ignored("anthropic", request)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude-sonnet-4-5-20250929", "claude-haiku-4-5", "claude-opus-4-6"})
    void claudeModelsThatTakeTemperatureOrTopPButNotBothGetTheTemperature(String model) {
        ChatCompletionRequest both = request(model, 0.3, NONE.withTopP(0.9).withTopK(40));

        assertThat(sent("anthropic", both).path("temperature").asDouble()).isEqualTo(0.3);
        assertThat(sent("anthropic", both).has("top_p")).isFalse();
        assertThat(sent("anthropic", both).path("top_k").asInt()).isEqualTo(40);
        assertThat(ignored("anthropic", both)).containsExactly(TOP_P);
        assertThat(ignored("anthropic", request(model, null, NONE.withTopP(0.9)))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude-3-5-sonnet-20241022", "claude-opus-4-20250514", "claude-sonnet-4@20250514"})
    void olderClaudeModelsGetEverythingTheyAreAskedFor(String model) {
        ChatCompletionRequest both = request(model, 0.3, NONE.withTopP(0.9).withTopK(40));

        assertThat(WireCapture.leaves(sent("anthropic", both))).containsKeys("temperature", "top_p", "top_k");
        assertThat(ignored("anthropic", both)).isEmpty();
    }

    @Test
    void withThinkingClaudeIgnoresTemperatureAndTopKAndTakesOnlyAHighTopP() {
        ChatCompletionRequest low = thinking(request("claude-sonnet-4-5", 0.3, NONE.withTopP(0.9).withTopK(40)));
        ChatCompletionRequest high = thinking(request("claude-sonnet-4-5", null, NONE.withTopP(0.97)));

        assertThat(WireCapture.leaves(sent("anthropic", low))).doesNotContainKeys("temperature", "top_p", "top_k");
        assertThat(ignored("anthropic", low)).containsExactlyInAnyOrder(TEMPERATURE, TOP_P, TOP_K);
        assertThat(sent("anthropic", high).path("top_p").asDouble()).isEqualTo(0.97);
        assertThat(ignored("anthropic", high)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini-3.6-flash", "gemini-3.8-flash", "gemini-4-carbon"})
    void geminiModelsThatNoLongerSampleAreSentNoSamplingParameters(String model) {
        ChatCompletionRequest request = request(model, 0.3, NONE.withTopP(0.9).withTopK(40).withFrequencyPenalty(0.5).withPresencePenalty(0.5)
                .withSeed(7L));

        assertThat(sent("gemini", request).path("generationConfig").propertyNames()).containsExactly("seed");
        assertThat(ignored("gemini", request)).containsExactlyInAnyOrder(TEMPERATURE, TOP_P, TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini-2.5-flash-lite", "gemini-3.1-pro-preview"})
    void earlierGeminiModelsGetTheirSamplingParametersButNoPenalties(String model) {
        assertThat(ignored("gemini", request(model, 0.3, NONE.withTopK(40).withFrequencyPenalty(0.5)))).containsExactly(FREQUENCY_PENALTY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini-2.5-pro", "gemini-2.5-flash", "gemini-3.7-flash"})
    void aStrictRequestIsNotSentToAGeminiNameThatIsServedByAModelWithoutSampling(String model) {
        assertThat(ignored("gemini", request(model, 0.3, NONE.withStrict(true)))).containsExactly(TEMPERATURE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"o3", "o4-mini", "gpt-5", "gpt-5-mini", "gpt-5-nano-2025-08-07"})
    void openAiReasoningModelsAreSentNoSamplingParameters(String model) {
        ChatCompletionRequest request = request(model, 0.3, NONE.withTopP(0.9).withFrequencyPenalty(0.5).withPresencePenalty(0.5)
                .withLogitBias(Map.of("1", 1)).withSeed(7L));

        assertThat(WireCapture.leaves(sent("openai", request)))
                .doesNotContainKeys("temperature", "top_p", "frequency_penalty", "presence_penalty", "logit_bias").containsKey("seed");
        assertThat(ignored("openai", request)).containsExactlyInAnyOrder(TEMPERATURE, TOP_P, FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS);
        assertThat(ignored("azure-openai", request)).isEqualTo(ignored("openai", request));
    }

    @Test
    void laterOpenAiReasoningModelsTakeATemperatureUnlessAskedToReason() {
        ChatCompletionRequest request = request("gpt-5.4", 0.3, NONE.withFrequencyPenalty(0.5));

        assertThat(ignored("openai", request)).containsExactly(FREQUENCY_PENALTY);
        assertThat(ignored("openai", thinking(request))).containsExactlyInAnyOrder(TEMPERATURE, FREQUENCY_PENALTY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gpt-4o", "gpt-4.1-mini"})
    void openAiModelsThatDoNotReasonGetThem(String model) {
        assertThat(ignored("openai", request(model, 0.3, NONE.withFrequencyPenalty(0.5).withLogitBias(Map.of("1", 1))))).isEmpty();
    }

    @Test
    void grokReasoningModelsTakeNoStopSequences() {
        assertThat(ignored("xai", request("grok-4.5", null, NONE.withStop(List.of("END"))))).containsExactly(STOP);
        assertThat(ignored("xai", request("grok-4.20-0309-non-reasoning", null, NONE.withStop(List.of("END"))))).isEmpty();
    }

    @Test
    void anIgnoredParameterThatAsksForNothingIsLeftOutWithoutAReport() {
        ChatCompletionRequest neutral = request("deepseek-chat", null, NONE.withFrequencyPenalty(0.0).withParallelToolCalls(true));

        assertThat(WireCapture.leaves(sent("deepseek", neutral))).doesNotContainKeys("frequency_penalty", "parallel_tool_calls");
        assertThat(ignored("deepseek", neutral)).isEmpty();
    }

    @Test
    void parallelToolCallsIsNotSentWithoutToolsWhichOpenAiRejects() {
        assertThat(sent("openai", request("gpt-4o", null, NONE.withParallelToolCalls(false))).has("parallel_tool_calls")).isFalse();
    }

    @Test
    void strictnessIsTheGatewaysBusinessAndNeverSent() {
        assertThat(sent("ollama", request("llama3", null, NONE.withStrict(true))).has("options")).isFalse();
        assertThat(sent("gemini", request("gemini-2.5-flash", null, NONE.withStrict(true))).has("generationConfig")).isFalse();
    }
}
