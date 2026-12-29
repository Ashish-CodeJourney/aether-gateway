package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.bedrock.EventStreamFrames;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The forms each provider has of its own for a failure that arrives
 * under a 200, a blocked answer and a finished stream. What the gateway
 * makes of a failure is the one table in {@link UpstreamFailureContractTest};
 * this is about recognising it.
 */
class ProviderFailureFormsTest {

    private record Streamed(List<StreamChunk> chunks, UpstreamFailure failure) {
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"code\":429,\"message\":\"m\"}                                       | 429 | provider_error       | true",
            "{\"code\":\"502\",\"message\":\"m\"}                                   | 502 | provider_error       | true",
            "{\"code\":\"rate_limit_exceeded\",\"message\":\"m\"}                   | 429 | provider_error       | true",
            "{\"type\":\"server_error\",\"code\":null,\"message\":\"m\"}            | 500 | provider_error       | true",
            "{\"type\":\"overloaded_error\",\"message\":\"m\"}                      | 529 | provider_error       | true",
            "{\"type\":\"invalid_request_error\",\"code\":null,\"message\":\"m\"}   | 400 | provider_error       | false",
            "{\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}      | 401 | provider_auth_failed | true",
            "{\"code\":200,\"message\":\"m\"}                                       | 500 | provider_error       | true",
            "{\"message\":\"no code at all\"}                                       | 500 | provider_error       | true",
            "\"just a string\"                                                      | 500 | provider_error       | true",
            "{\"code\":403,\"message\":\"m\",\"metadata\":{\"error_type\":\"content_policy_violation\"}} | 400 | content_filtered | false",
            "{\"code\":403,\"message\":\"m\",\"metadata\":{\"reasons\":[\"violence\"]}}                  | 400 | content_filtered | false"})
    void anErrorObjectFromAnOpenAiCompatibleProviderIsReadTheSameInAStreamAndInABody(String error, int status, String code, boolean retryable)
            throws IOException {
        UpstreamFailure streamed = stream("openrouter", sse("{\"id\":\"c1\",\"error\":" + error + "}")).failure();
        UpstreamFailure answered = chat("openrouter", 200, "{\"id\":\"c1\",\"error\":" + error + "}");

        assertThat(streamed).isEqualTo(answered);
        assertThat(streamed.httpStatus()).isEqualTo(status);
        assertThat(streamed.errorCode()).isEqualTo(code);
        assertThat(FailureClassifier.failsOver(streamed.asProviderError())).isEqualTo(retryable);
    }

    @Test
    void aStreamThatFinishesWithAnErrorButNoErrorObjectIsAFailure() throws IOException {
        assertThat(stream("openrouter", sse("{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"error\"}]}")).failure())
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::retryable).containsExactly(500, true);
    }

    @Test
    void anErrorOllamaReportsUnderA200IsAFailureOfTheProvider() throws IOException {
        assertThat(chat("ollama", 200, "{\"error\":\"model runner has unexpectedly stopped\"}"))
                .isEqualTo(new UpstreamFailure(500, "provider_error", "model runner has unexpectedly stopped", true));
    }

    @Test
    void aGoogleErrorInsideAStreamKeepsTheWaitItAsksFor() throws IOException {
        UpstreamFailure failure = stream("gemini", sse("""
                {"error":{"code":429,"message":"Resource exhausted","status":"RESOURCE_EXHAUSTED","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"20s"}]}}""")).failure();

        assertThat(failure.httpStatus()).isEqualTo(429);
        assertThat(failure.retryAfter()).contains(Duration.ofSeconds(20));
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "azure-openai"})
    void aPromptTheFilterRefusesUpFrontIsFilteredContentAndNamesWhatWasFound(String type) throws IOException {
        String body = """
                {"error":{"message":"The response was filtered","type":null,"param":"prompt","code":"content_filter","status":400,
                 "innererror":{"code":"ResponsibleAIPolicyViolation","content_filter_result":{
                   "hate":{"filtered":false,"severity":"safe"},"violence":{"filtered":true,"severity":"high"},"jailbreak":{"filtered":true,"detected":true}}}}}""";

        assertFiltered(chat(type, 400, body), "violence, jailbreak");
        assertFiltered(stream(type, new MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json").setBody(body)).failure(),
                "violence, jailbreak");
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "azure-openai", "gemini", UpstreamFailureFixtures.VERTEX_GOOGLE, "openrouter"})
    void aBlockReportedInsideAnArrayIsFilteredContent(String type) throws IOException {
        String body = """
                [{"error":{"message":"filtered","code":"content_filter","innererror":{"content_filter_result":{"violence":{"filtered":true}}}}}]""";

        assertFiltered(chat(type, 400, body), "violence");
        assertFiltered(stream(type, new MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json").setBody(body)).failure(),
                "violence");
    }

    /** Several errors may be sent in one array; the first element that has one counts. */
    @Test
    void theErrorOfAnArrayIsFoundWhereverItStands() throws IOException {
        assertThat(chat("gemini", 400, """
                [{},{"error":{"code":400,"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}]""").errorCode())
                .isEqualTo("provider_auth_failed");
    }

    @Test
    void inputOpenRouterFlagsUnderA403IsFilteredContentAndNotARefusedKey() throws IOException {
        assertFiltered(chat("openrouter", 403, """
                {"error":{"code":403,"message":"flagged","metadata":{"reasons":["harassment"],"flagged_input":"x","provider_name":"p","model_slug":"m"}}}"""),
                "harassment");
    }

    @Test
    void anAnswerAzureFiltersPartWayNamesTheCategory() throws IOException {
        Streamed streamed = stream("azure-openai", sse(
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hello\"},\"finish_reason\":null}]}",
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"content_filter\",\"content_filter_results\":{\"self_harm\":{\"filtered\":true,\"severity\":\"medium\"}}}]}",
                "[DONE]"));

        assertThat(streamed.chunks()).hasSize(1);
        assertFiltered(streamed.failure(), "self_harm");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini", UpstreamFailureFixtures.VERTEX_GOOGLE})
    void aPromptGeminiBlocksHasNoCandidatesAndNamesTheReason(String type) throws IOException {
        String blocked = "{\"promptFeedback\":{\"blockReason\":\"PROHIBITED_CONTENT\"},\"usageMetadata\":{\"promptTokenCount\":4}}";

        assertFiltered(chat(type, 200, blocked), "PROHIBITED_CONTENT");
        assertFiltered(stream(type, sse(blocked)).failure(), "PROHIBITED_CONTENT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "IMAGE_PROHIBITED_CONTENT", "MODEL_ARMOR"})
    void everyFinishReasonGeminiGivesForBlockedContentIsFilteredContent(String reason) throws IOException {
        assertFiltered(chat("gemini", 200, "{\"candidates\":[{\"finishReason\":\"" + reason + "\",\"index\":0}]}"), reason);
    }

    @Test
    void aGeminiStreamMayCarryAChunkWithoutCandidates() throws IOException {
        Streamed streamed = stream("gemini", sse(
                "{\"usageMetadata\":{\"promptTokenCount\":4}}",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}],\"role\":\"model\"},\"finishReason\":\"STOP\",\"index\":0}]}"));

        assertThat(streamed.failure()).isNull();
        assertThat(streamed.chunks()).extracting(StreamChunk::deltaContent).containsExactly("Hi", "");
        assertThat(streamed.chunks().getLast().usage()).isEqualTo(Usage.of(4, 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"anthropic", "vertex", "bedrock"})
    void aRefusalFromClaudeNamesThePolicyCategory(String type) throws IOException {
        String delta = "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\",\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\"}}}";

        assertFiltered(chat(type, 200, "{\"id\":\"m\",\"content\":[],\"stop_reason\":\"refusal\",\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\"}}"), "cyber");
        assertFiltered(stream(type, "bedrock".equals(type) ? frames(EventStreamFrames.chunk(delta)) : sse(delta)).failure(), "cyber");
    }

    private static final String BLOCKED = """
            {"outputAssessments":{"g1":[{"topicPolicy":{"topics":[{"name":"n","type":"DENY","action":"BLOCKED"}]},
              "sensitiveInformationPolicy":{"piiEntities":[{"type":"NAME","match":"Jane Roe","action":"ANONYMIZED"}]}}]}}""";
    private static final String MASKED = """
            {"modelOutput":["Jane Roe said BLOCKED"],
             "outputAssessments":{"g1":[{"sensitiveInformationPolicy":{"piiEntities":[{"type":"NAME","match":"Jane Roe","action":"ANONYMIZED"}]}}]}}""";

    private static String invokeModelAnswer(String trace) {
        return "{\"id\":\"m\",\"content\":[{\"type\":\"text\",\"text\":\"{NAME} said\"}],\"stop_reason\":\"end_turn\","
                + "\"usage\":{\"input_tokens\":3,\"output_tokens\":4}," + invokeModelIntervention(trace) + "}";
    }

    private static String invokeModelIntervention(String trace) {
        return "\"amazon-bedrock-guardrailAction\":\"INTERVENED\""
                + (trace == null ? "" : ",\"amazon-bedrock-trace\":{\"guardrail\":" + trace + "}");
    }

    private static MockResponse invokeModelStream(String trace) {
        return frames(
                EventStreamFrames.chunk("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"{NAME} said\"},"
                        + "\"amazon-bedrock-guardrailAction\":\"INTERVENED\"}"),
                EventStreamFrames.chunk("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}"),
                EventStreamFrames.chunk("{\"type\":\"message_stop\"," + invokeModelIntervention(trace) + "}"));
    }

    private static String converseAnswer(String trace) {
        return "{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":[{\"text\":\"{NAME} said\"}]}},\"stopReason\":\"guardrail_intervened\","
                + "\"usage\":{\"inputTokens\":3,\"outputTokens\":4}" + converseTrace(trace) + "}";
    }

    private static String converseTrace(String trace) {
        return trace == null ? "" : ",\"trace\":{\"guardrail\":" + trace + "}";
    }

    private static MockResponse converseStream(String trace) {
        return frames(
                EventStreamFrames.event("contentBlockDelta", "{\"contentBlockIndex\":0,\"delta\":{\"text\":\"{NAME} said\"}}"),
                EventStreamFrames.event("messageStop", "{\"stopReason\":\"guardrail_intervened\"}"),
                EventStreamFrames.event("metadata", "{\"usage\":{\"inputTokens\":3,\"outputTokens\":4}" + converseTrace(trace) + "}"));
    }

    @Test
    void aGuardrailWhoseTraceShowsABlockIsFilteredContentAndTheTraceIsNotQuoted() throws IOException {
        List<UpstreamFailure> failures = List.of(
                chat("bedrock", 200, invokeModelAnswer(BLOCKED)), stream("bedrock", invokeModelStream(BLOCKED)).failure(),
                chat("bedrock-converse", 200, converseAnswer(BLOCKED)), stream("bedrock-converse", converseStream(BLOCKED)).failure());

        assertThat(failures).allSatisfy(failure -> {
            assertFiltered(failure, "guardrail_intervened");
            assertThat(failure.usage()).contains(Usage.of(3, 4));
        });
    }

    /** Amazon reports a masked answer as an intervention too, and only the trace tells it from a block. */
    @Test
    void aGuardrailThatOnlyMaskedTextLeavesAnOrdinaryAnswer() throws IOException {
        assertAnswered("bedrock", invokeModelAnswer(MASKED), invokeModelStream(MASKED), "stop");
        assertAnswered("bedrock-converse", converseAnswer(MASKED), converseStream(MASKED), "stop");
    }

    @Test
    void withoutATraceTheTextIsReturnedAndMarkedAsFiltered() throws IOException {
        assertAnswered("bedrock", invokeModelAnswer(null), invokeModelStream(null), "content_filter");
        assertAnswered("bedrock-converse", converseAnswer(null), converseStream(null), "content_filter");
    }

    private static void assertAnswered(String type, String body, MockResponse streamed, String finishReason) throws IOException {
        var choice = answer(type, body).choices().getFirst();
        assertThat(choice.message().content()).isEqualTo("{NAME} said");
        assertThat(choice.finishReason()).isEqualTo(finishReason);

        Streamed stream = stream(type, streamed);
        assertThat(stream.failure()).isNull();
        assertThat(stream.chunks()).extracting(StreamChunk::deltaContent).containsExactly("{NAME} said", "");
        assertThat(stream.chunks().getLast().finishReason()).isEqualTo(finishReason);
        assertThat(stream.chunks().getLast().usage()).isEqualTo(Usage.of(3, 4));
    }

    /** A block says so in the body that is thrown away with it, or in an event after the one that ended the answer. */
    @Test
    void usageReportedWithAFilteredAnswerIsKept() throws IOException {
        Usage usage = Usage.of(3, 4);
        assertThat(chat("openai", 200, "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"\"},\"finish_reason\":\"content_filter\"}],"
                + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7}}").usage()).contains(usage);
        assertThat(stream("openai", sse(
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"content_filter\"}]}",
                "{\"id\":\"c1\",\"choices\":[],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7}}", "[DONE]")).failure().usage()).contains(usage);
        String gemini = "{\"candidates\":[{\"finishReason\":\"SAFETY\",\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":4}}";
        assertThat(chat("gemini", 200, gemini).usage()).contains(usage);
        assertThat(stream("gemini", sse(gemini)).failure().usage()).contains(usage);
        assertThat(chat("anthropic", 200, "{\"id\":\"m\",\"content\":[],\"stop_reason\":\"refusal\",\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}").usage())
                .contains(usage);
        assertThat(stream("anthropic", sse(
                "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":3,\"output_tokens\":1}}}",
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\"},\"usage\":{\"output_tokens\":4}}")).failure().usage()).contains(usage);
        assertThat(chat("bedrock-converse", 200, converseAnswer(null).replace("guardrail_intervened", "content_filtered")).usage()).contains(usage);
        assertThat(stream("bedrock-converse", frames(
                EventStreamFrames.event("messageStop", "{\"stopReason\":\"content_filtered\"}"),
                EventStreamFrames.event("metadata", "{\"usage\":{\"inputTokens\":3,\"outputTokens\":4}}"))).failure().usage()).contains(usage);
    }

    @Test
    void aFilteredAnswerWithoutReportedUsageHasNone() throws IOException {
        assertThat(stream("openai", sse("{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"content_filter\"}]}", "[DONE]"))
                .failure().usage()).isEmpty();
        assertThat(chat("gemini", 200, "{\"candidates\":[{\"finishReason\":\"SAFETY\",\"index\":0}]}").usage()).isEmpty();
        assertThat(chat("anthropic", 200, "{\"id\":\"m\",\"content\":[],\"stop_reason\":\"refusal\"}").usage()).isEmpty();
    }

    @Test
    void aStreamThatBreaksAfterItsAnswerWasBlockedIsStillFilteredContent() throws IOException {
        assertThat(stream("openai", sse("{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"content_filter\"}]}", "{\"id\": broken"))
                .failure().errorCode()).isEqualTo("content_filtered");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "\"  \"", "{}", "false", "null", "0", "[]"})
    void anErrorFieldThatSaysNothingIsNotAFailure(String nothing) throws IOException {
        String error = "\"error\":" + nothing + ",";
        String openAi = "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"Hi\"},\"delta\":{\"content\":\"Hi\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
        String gemini = "\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}],\"role\":\"model\"},\"finishReason\":\"STOP\",\"index\":0}]}";

        assertThat(chat("openai", 200, "{" + error + openAi)).isNull();
        assertThat(stream("openai", sse("{" + error + openAi)).failure()).isNull();
        assertThat(chat("gemini", 200, "{" + error + gemini)).isNull();
        assertThat(chat("ollama", 200, "{" + error + "\"message\":{\"role\":\"assistant\",\"content\":\"Hi\"},\"done\":true}")).isNull();
        assertThat(chat("anthropic", 200, "{" + error + "\"id\":\"m\",\"content\":[{\"type\":\"text\",\"text\":\"Hi\"}],\"stop_reason\":\"end_turn\"}")).isNull();
        assertThat(embeddings("openai", "{" + error + "\"data\":[{\"index\":0,\"embedding\":[0.1]}]}")).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "anthropic        | {\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"m\"}} | 400 | provider_error",
            "anthropic        | {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"m\"}}      | 529 | provider_error",
            "vertex           | {\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"m\"}} | 400 | provider_error",
            "bedrock          | {\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"m\"}}  | 401 | provider_auth_failed",
            "bedrock-converse | {\"__type\":\"ValidationException\",\"message\":\"m\"}                                 | 400 | provider_error",
            "bedrock-converse | {\"__type\":\"com.amazon.coral.service#ThrottlingException\",\"message\":\"m\"}         | 429 | provider_error"})
    void anErrorObjectInPlaceOfAnAnswerIsClassifiedByWhatItSays(String type, String body, int status, String code) throws IOException {
        assertThat(chat(type, 200, body)).extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode).containsExactly(status, code);
    }

    @ParameterizedTest
    @CsvSource({
            "API_KEY_INVALID, 401", "UNAUTHENTICATED, 401", "invalid_api_key, 401", "authentication_error, 401", "IncompleteSignature, 401",
            "NotAuthorized, 401", "InvalidSignatureException, 403", "InvalidClientTokenId, 403", "UnrecognizedClientException, 403",
            "ExpiredTokenException, 403"})
    void everyNameForARefusedKeyIsKnownUnderA200AndUnderA400(String name, int status) throws IOException {
        for (String type : List.of("bedrock", "bedrock-converse")) {
            String body = "{\"__type\":\"" + name + "\",\"message\":\"m\"}";
            assertThat(chat(type, 200, body)).as(type).extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode)
                    .containsExactly(status, "provider_auth_failed");
            assertThat(chat(type, 400, body)).as(type).extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode)
                    .containsExactly(401, "provider_auth_failed");
        }
        assertThat(chat("openai", 200, "{\"error\":{\"code\":\"" + name + "\",\"message\":\"m\"}}"))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode).containsExactly(status, "provider_auth_failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mock", "openai", "azure-openai", "gemini"})
    void anErrorObjectInPlaceOfEmbeddingsIsClassifiedByWhatItSays(String type) throws IOException {
        assertThat(embeddings(type, "{\"error\":{\"code\":400,\"message\":\"too long\"}}"))
                .isEqualTo(new UpstreamFailure(400, "provider_error", "too long", false));
    }

    /** A 400 is the request's fault unless the provider says that it is the key's. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "xai     | {\"code\":\"Client specified an invalid argument\",\"error\":\"Argument not supported: Incorrect API key provided\"} | 400 | provider_error",
            "gemini  | {\"error\":{\"code\":400,\"message\":\"API key not valid\",\"status\":\"INVALID_ARGUMENT\"}}                | 400 | provider_error",
            "bedrock | {\"__type\":\"IncompleteSignature\",\"message\":\"m\"}                                                     | 401 | provider_auth_failed",
            "bedrock | {\"__type\":\"NotAuthorized\",\"message\":\"m\"}                                                           | 401 | provider_auth_failed",
            "bedrock | {\"__type\":\"ValidationException\",\"message\":\"m\"}                                                     | 400 | provider_error"})
    void aBadRequestIsAboutTheKeyOnlyWhenTheProviderSaysSo(String type, String body, int status, String code) throws IOException {
        assertThat(chat(type, 400, body)).extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode).containsExactly(status, code);
    }

    @Test
    void theOperatorIsToldWhatKindOfRefusalItWasOnlyWhenThatIsAName() throws IOException {
        assertThat(chat("anthropic", 403, "{\"error\":{\"type\":\"permission_error\",\"message\":\"m\"}}").providerCode()).contains("permission_error");
        assertThat(chat("openai", 403, "{\"error\":{\"code\":\"unsupported country: sk-1\",\"type\":\"request_forbidden\"}}").providerCode())
                .contains("request_forbidden");
        assertThat(chat("openai", 403, "{\"error\":{\"code\":\"" + "x".repeat(65) + "\"}}").providerCode()).isEmpty();
        assertThat(chat("openai", 403, "<html>blocked</html>").providerCode()).isEmpty();
        assertThat(chat("openai", 400, "{\"error\":{\"code\":\"context_length_exceeded\"}}").providerCode()).isEmpty();
    }

    /** A blocked answer may leave out what an answer consists of; that it was blocked is still what is reported. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "bedrock-converse | {\"stopReason\":\"content_filtered\",\"usage\":{\"inputTokens\":3,\"outputTokens\":4}}",
            "bedrock-converse | {\"stopReason\":\"guardrail_intervened\",\"output\":{},\"usage\":{\"inputTokens\":3,\"outputTokens\":4},\"trace\":{\"guardrail\":{\"inputAssessment\":{\"g\":{\"topicPolicy\":{\"topics\":[{\"action\":\"BLOCKED\"}]}}}}}}",
            "bedrock-converse | {\"stopReason\":\"guardrail_intervened\",\"usage\":{\"inputTokens\":3,\"outputTokens\":4}}",
            "bedrock          | {\"id\":\"m\",\"amazon-bedrock-guardrailAction\":\"INTERVENED\",\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}",
            "anthropic        | {\"id\":\"m\",\"stop_reason\":\"refusal\",\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}",
            "vertex           | {\"id\":\"m\",\"stop_reason\":\"refusal\",\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}",
            "bedrock          | {\"id\":\"m\",\"stop_reason\":\"refusal\",\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}",
            "openai           | {\"id\":\"c\",\"choices\":[{\"index\":0,\"finish_reason\":\"content_filter\"}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7}}",
            "azure-openai     | {\"id\":\"c\",\"choices\":[{\"index\":0,\"finish_reason\":\"content_filter\"}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7}}",
            "mock             | {\"id\":\"c\",\"choices\":[{\"index\":0,\"finish_reason\":\"content_filter\"}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7}}",
            "gemini           | {\"candidates\":[{\"index\":0,\"finishReason\":\"SAFETY\"}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":4}}"})
    void aBlockedAnswerWithoutAnythingInItIsFilteredContentNotAnUnusableResponse(String type, String body) throws IOException {
        UpstreamFailure failure = chat(type, 200, body);

        assertThat(failure.errorCode()).isEqualTo("content_filtered");
        assertThat(failure.usage()).map(Usage::totalTokens).contains(7);
    }

    @Test
    void anAnswerThatWasNotBlockedByAGuardrailIsAnAnswer() throws IOException {
        assertThat(chat("bedrock", 200,
                "{\"id\":\"m\",\"content\":[{\"type\":\"text\",\"text\":\"Hi\"}],\"stop_reason\":\"end_turn\",\"amazon-bedrock-guardrailAction\":\"NONE\"}")).isNull();
    }

    @Test
    void aStreamIsCompleteOnceItGaveAFinishReasonEvenWithoutItsClosingEvent() throws IOException {
        assertComplete(stream("openai", sse("{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi\"},\"finish_reason\":\"length\"}]}")), "length");
        assertComplete(stream("anthropic", sse("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"}}")), "length");
        assertComplete(stream("bedrock-converse", frames(EventStreamFrames.event("messageStop", "{\"stopReason\":\"max_tokens\"}"))), "length");
    }

    @Test
    void anOpenAiCompatibleStreamIsCompleteAtDoneEvenWithoutAFinishReason() throws IOException {
        Streamed streamed = stream("openai-compatible", sse(
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi\"},\"finish_reason\":null}]}", "[DONE]"));

        assertThat(streamed.failure()).isNull();
        assertThat(streamed.chunks()).extracting(StreamChunk::last).containsExactly(false, true);
    }

    @Test
    void aFinishedStreamHasExactlyOneLastChunk() throws IOException {
        Streamed anthropic = stream("anthropic", sse(
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}", "{\"type\":\"message_stop\"}"));
        Streamed converse = stream("bedrock-converse", frames(
                EventStreamFrames.event("messageStop", "{\"stopReason\":\"end_turn\"}"),
                EventStreamFrames.event("metadata", "{\"usage\":{\"inputTokens\":1,\"outputTokens\":2}}")));

        assertComplete(anthropic, "stop");
        assertComplete(converse, "stop");
        assertThat(converse.chunks().getFirst().usage()).isNotNull();
    }

    @Test
    void aKeepAliveCommentInAStreamIsNotAChunk() throws IOException {
        Streamed streamed = stream("openrouter", new MockResponse().setHeader("Content-Type", "text/event-stream").setBody("""
                : OPENROUTER PROCESSING

                data: {"id":"c1","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":"stop"}]}

                data: [DONE]

                """));

        assertComplete(streamed, "stop");
    }

    private static void assertComplete(Streamed streamed, String finishReason) {
        assertThat(streamed.failure()).isNull();
        assertThat(streamed.chunks()).singleElement().satisfies(chunk -> {
            assertThat(chunk.last()).isTrue();
            assertThat(chunk.finishReason()).isEqualTo(finishReason);
        });
    }

    private static void assertFiltered(UpstreamFailure failure, String category) {
        assertThat(failure).isNotNull();
        assertThat(failure.errorCode()).isEqualTo("content_filtered");
        assertThat(failure.httpStatus()).isEqualTo(400);
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.message()).endsWith(": " + category);
    }

    private static MockResponse sse(String... events) {
        StringBuilder body = new StringBuilder();
        List.of(events).forEach(event -> body.append("data: ").append(event.strip()).append("\n\n"));
        return new MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body.toString());
    }

    private static MockResponse frames(byte[]... frames) {
        return new MockResponse().setHeader("Content-Type", "application/vnd.amazon.eventstream")
                .setBody(new Buffer().write(EventStreamFrames.concat(frames)));
    }

    /** The failure, or null when the adapter answered. */
    private static UpstreamFailure chat(String type, int status, String body) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
                    .setBody(new Buffer().write(body.getBytes(StandardCharsets.UTF_8))));
            return adapter(type, server).invoke(request(false)) instanceof ProviderResponse.ProviderError error
                    ? UpstreamFailure.from(error)
                    : null;
        }
    }

    private static ChatCompletionResponse answer(String type, String body) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body));
            return ((ProviderResponse.Completion) adapter(type, server).invoke(request(false))).response();
        }
    }

    /** The failure, or null when the adapter answered. */
    private static UpstreamFailure embeddings(String type, String body) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body));
            return adapter(type, server).embed(new EmbeddingRequest(UpstreamFailureFixtures.MODEL, List.of("hello"), null)) instanceof EmbeddingOutcome.Failure failure
                    ? UpstreamFailure.from(failure.error())
                    : null;
        }
    }

    private static Streamed stream(String type, MockResponse response) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(response);
            List<StreamChunk> chunks = new ArrayList<>();
            try {
                JdkFlowAdapter.flowPublisherToFlux(adapter(type, server).invokeStreaming(request(true)))
                        .doOnNext(chunks::add)
                        .blockLast(Duration.ofSeconds(20));
                return new Streamed(List.copyOf(chunks), null);
            } catch (ProviderStreamException failure) {
                return new Streamed(List.copyOf(chunks), UpstreamFailure.from(failure));
            }
        }
    }

    private static com.aether.gateway.core.port.ProviderAdapter adapter(String type, MockWebServer server) {
        String url = server.url("/").toString();
        return UpstreamFailureFixtures.all().stream().filter(fixture -> fixture.type().equals(type)).findFirst().orElseThrow()
                .adapter(url.substring(0, url.length() - 1), RestClient.builder(), WebClient.builder());
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(UpstreamFailureFixtures.MODEL, List.of(new ChatMessage("user", "hello")), stream);
    }
}
