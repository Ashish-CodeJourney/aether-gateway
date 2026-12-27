package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.ChatResult;
import com.aether.gateway.testkit.StreamResult;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The acceptance criteria of issue #175, end to end: real provider
 * adapters record against a stub upstream on a local socket, the
 * cassette goes to a file, and replay answers from the file through the
 * production router with no network.
 */
@Execution(ExecutionMode.SAME_THREAD)
class CassetteAcceptanceTest {

    private static final String API_KEY = "sk-proj-Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2Lz";
    private static final RecordingEnvironment DEVELOPER_MACHINE = RecordingEnvironment.of(key -> null, key -> null);
    private static final String TOOL_ARGUMENTS = "{\"id\": 42,  \"note\": \"caf\u00e9 \\\"quoted\\\"\"}";
    private static final String LOOKUP_ORDER =
            "{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\",\"parameters\":{\"type\":\"object\"}}}";

    @TempDir
    Path cassettes;

    private MockWebServer openAiUpstream;
    private MockWebServer anthropicUpstream;

    @BeforeEach
    void startUpstreams() throws IOException {
        openAiUpstream = new MockWebServer();
        openAiUpstream.start();
        anthropicUpstream = new MockWebServer();
        anthropicUpstream.start();
    }

    @AfterEach
    void stopUpstreams() throws IOException {
        openAiUpstream.shutdown();
        anthropicUpstream.shutdown();
    }

    private ProviderAdapter openAiCompatible(String name) {
        return new OpenAiCompatibleAdapter(name, openAiUpstream.url("/v1").toString(), API_KEY, RestClient.builder(), WebClient.builder());
    }

    private ProviderAdapter anthropic(String name) {
        return new AnthropicAdapter(name, anthropicUpstream.url("/v1").toString(), API_KEY, 1024, RestClient.builder(), WebClient.builder());
    }

    private CassetteSession session(String name, CassetteMode mode) {
        return CassetteSession.builder()
                .store(CassetteStore.directory(cassettes))
                .name(name)
                .mode(mode)
                .environment(DEVELOPER_MACHINE)
                .redaction(Redaction.defaults().secrets(API_KEY))
                .open();
    }

    private String fileOf(String name) throws IOException {
        return Files.readString(cassettes.resolve(name + ".json"));
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static MockResponse openAiAnswer(String text) {
        return json("""
                {"id":"chatcmpl-abc","object":"chat.completion","created":1766700000,"model":"gpt-4o-2024-08-06",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16}}""".formatted(text));
    }

    private static MockResponse anthropicAnswer(String text) {
        return json("""
                {"id":"msg_abc","type":"message","role":"assistant","model":"claude-sonnet-4-5",
                 "content":[{"type":"text","text":"%s"}],"stop_reason":"end_turn",
                 "usage":{"input_tokens":12,"output_tokens":4}}""".formatted(text));
    }

    private static MockResponse openAiToolCall() {
        return json("""
                {"id":"chatcmpl-tool","object":"chat.completion","created":1766700001,"model":"gpt-4o-2024-08-06",
                 "choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[
                   {"id":"call_1","type":"function","function":{"name":"lookup_order","arguments":%s}}]},"finish_reason":"tool_calls"}],
                 "usage":{"prompt_tokens":58,"completion_tokens":14,"total_tokens":72}}""".formatted(Json.quote(TOOL_ARGUMENTS)));
    }

    private static String sse(String delta, String finishReason) {
        return "data: {\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"created\":1766700002,\"model\":\"gpt-4o-2024-08-06\","
                + "\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":" + finishReason + "}]}\n\n";
    }

    private static MockResponse openAiStream() {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(
                sse("{\"role\":\"assistant\",\"content\":\"Let me \"}", "null")
                        + sse("{\"content\":\"check.\"}", "null")
                        + sse("{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"lookup_order\",\"arguments\":\"\"}}]}", "null")
                        + sse("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"id\\\"\"}}]}", "null")
                        + sse("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\": 42,  \\\"note\\\": \\\"caf\u00e9\\\"}\"}}]}", "null")
                        + sse("{}", "\"tool_calls\"")
                        + "data: {\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"created\":1766700002,\"model\":\"gpt-4o-2024-08-06\","
                        + "\"choices\":[],\"usage\":{\"prompt_tokens\":58,\"completion_tokens\":17,\"total_tokens\":75}}\n\n"
                        + "data: [DONE]\n\n");
    }

    private static ChatCompletionRequest whereIsOrder42(boolean stream) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Where is order 42?")), stream, 0.2, List.of(LOOKUP_ORDER));
    }

    @Test
    void anInteractionRecordedAgainstAnUpstreamIsReplayedWithNoNetwork() throws IOException {
        openAiUpstream.enqueue(openAiAnswer("Refund approved"));
        ChatResult live;
        try (CassetteSession recording = session("RefundTest/answers", CassetteMode.RECORD)) {
            AetherTestGateway gateway = AetherTestGateway.of(recording.provider(openAiCompatible("primary")));
            live = gateway.chat("gpt-4o", "Can I get a refund?");
            assertThatThrownBy(() -> assertThatAether(gateway).madeNoExternalProviderCalls()).isInstanceOf(AssertionError.class);
        }
        assertThat(live.text()).isEqualTo("Refund approved");
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);
        assertThat(fileOf("RefundTest/answers")).doesNotContain(API_KEY).doesNotContainIgnoringCase("authorization").doesNotContainIgnoringCase("bearer");

        try (CassetteSession replay = session("RefundTest/answers", CassetteMode.REPLAY)) {
            AetherTestGateway gateway = AetherTestGateway.of(replay.provider(openAiCompatible("primary")));

            ChatResult replayed = gateway.chat("gpt-4o", "Can I get a refund?");

            assertThat(replayed.completion()).isEqualTo(live.completion());
            assertThat(replayed.usage()).isEqualTo(new Usage(12, 4, 16));
            assertThatAether(gateway).usedProvider("primary").madeNoExternalProviderCalls();
        }
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);

        openAiUpstream.shutdown();
        try (CassetteSession offline = session("RefundTest/answers", CassetteMode.REPLAY)) {
            assertThat(AetherTestGateway.of(offline.provider(openAiCompatible("primary"))).chat("gpt-4o", "Can I get a refund?").text())
                    .isEqualTo("Refund approved");
            offline.verifyAllInteractionsUsed();
        }
    }

    @Test
    void aChangedRequestFailsTheTestWithAReadableDiff() {
        openAiUpstream.enqueue(openAiAnswer("Refund approved"));
        try (CassetteSession recording = session("RefundTest/answers", CassetteMode.RECORD)) {
            AetherTestGateway.of(recording.provider(openAiCompatible("primary"))).chat("gpt-4o", "Can I get a refund?");
        }

        CassetteSession replay = session("RefundTest/answers", CassetteMode.REPLAY);
        AetherTestGateway gateway = AetherTestGateway.of(replay.provider(openAiCompatible("primary")));

        assertThatThrownBy(() -> gateway.chat("gpt-4o-mini", "Can I get a refund for order 42?"))
                .isInstanceOf(CassetteMismatchError.class)
                .hasMessage("""
                        No recorded interaction in cassette "RefundTest/answers" matches this chat request to provider "primary".

                        Closest is interaction #1, which differs in 2 fields:
                          model
                            recorded: "gpt-4o"
                            received: "gpt-4o-mini"
                          messages[0].content
                            recorded: "Can I get a refund?"
                            received: "Can I get a refund for order 42?"

                        The cassette holds 1 interaction, 0 of them replayed so far. Replay never calls a provider:
                        if the request changed on purpose, record the cassette again with -Daether.testkit.mode=record or AETHER_TESTKIT_MODE=record.""");
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);
    }

    @Test
    void aPlantedSecretBlocksTheRecordingAndNoFileIsWritten() {
        openAiUpstream.enqueue(openAiAnswer("Done"));
        String toolNamedAfterTheKey = "{\"type\":\"function\",\"function\":{\"name\":\"call_api\",\"parameters\":{\"type\":\"object\","
                + "\"properties\":{\"" + API_KEY + "\":{\"type\":\"string\"}}}}}";
        CassetteSession recording = session("RefundTest/leaks", CassetteMode.RECORD);
        AetherTestGateway gateway = AetherTestGateway.of(recording.provider(openAiCompatible("primary")));

        gateway.chat(new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Call the API")), false, null, List.of(toolNamedAfterTheKey)));

        assertThatThrownBy(recording::close)
                .isInstanceOf(CassetteSecretException.class)
                .hasMessageStartingWith("Cassette \"RefundTest/leaks\" was not written: it would contain a secret that masking could not remove.")
                .satisfies(refusal -> assertThat(refusal.getMessage()).doesNotContain(API_KEY));
        assertThat(cassettes.resolve("RefundTest/leaks.json")).doesNotExist();
        assertThat(cassettes).isEmptyDirectory();
    }

    @Test
    void aSecretInAPromptIsMaskedAndTheRecordingIsKept() throws IOException {
        openAiUpstream.enqueue(openAiAnswer("I will not repeat it."));
        try (CassetteSession recording = session("RefundTest/masked", CassetteMode.RECORD)) {
            AetherTestGateway.of(recording.provider(openAiCompatible("primary"))).chat("gpt-4o", "My key is " + API_KEY + ", is that safe?");
        }

        assertThat(fileOf("RefundTest/masked")).doesNotContain(API_KEY).contains("My key is [SECRET_1], is that safe?");
        try (CassetteSession replay = session("RefundTest/masked", CassetteMode.REPLAY)) {
            assertThat(AetherTestGateway.of(replay.provider("primary")).chat("gpt-4o", "My key is " + API_KEY + ", is that safe?").text())
                    .isEqualTo("I will not repeat it.");
        }
    }

    @Test
    void aToolCallRoundTripsByteForByteThroughTheFile() throws IOException {
        openAiUpstream.enqueue(openAiToolCall());
        ChatResult live;
        try (CassetteSession recording = session("OrderTest/toolCall", CassetteMode.RECORD)) {
            live = AetherTestGateway.of(recording.provider(openAiCompatible("primary"))).chat(whereIsOrder42(false));
        }
        String file = fileOf("OrderTest/toolCall");

        try (CassetteSession replay = session("OrderTest/toolCall", CassetteMode.REPLAY)) {
            ChatResult replayed = AetherTestGateway.of(replay.provider("primary")).chat(whereIsOrder42(false));

            assertThat(replayed.completion()).isEqualTo(live.completion());
            assertThat(replayed.toolCalls()).containsExactly(new ToolCall("call_1", "function", "lookup_order", TOOL_ARGUMENTS));
            assertThat(replayed.finishReason()).isEqualTo("tool_calls");
            assertThat(replayed.usage()).isEqualTo(new Usage(58, 14, 72));
            assertThat(Cassette.of(replay.interactions()).toJson()).isEqualTo(file);
        }
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);
    }

    @Test
    void aStreamRoundTripsByteForByteThroughTheFile() throws IOException {
        openAiUpstream.enqueue(openAiStream());
        StreamResult live;
        try (CassetteSession recording = session("OrderTest/stream", CassetteMode.RECORD)) {
            live = StreamResult.of(AetherTestGateway.of(recording.provider(openAiCompatible("primary"))).stream(whereIsOrder42(true)));
        }
        String file = fileOf("OrderTest/stream");
        assertThat(live.completed()).isTrue();
        assertThat(live.chunks()).hasSize(6);

        try (CassetteSession replay = session("OrderTest/stream", CassetteMode.REPLAY)) {
            AetherTestGateway gateway = AetherTestGateway.of(replay.provider("primary"));

            StreamResult replayed = StreamResult.of(gateway.stream(whereIsOrder42(true)));

            assertThat(replayed.chunks()).isEqualTo(live.chunks());
            assertThat(replayed.completed()).isTrue();
            assertThat(replayed.text()).isEqualTo("Let me check.");
            assertThat(replayed.chunks().stream().flatMap(chunk -> chunk.toolCallDeltas().stream()).map(ToolCallDelta::argumentsFragment)
                    .filter(Objects::nonNull).collect(Collectors.joining())).isEqualTo("{\"id\": 42,  \"note\": \"caf\u00e9\"}");
            assertThat(replayed.finishReason()).contains("tool_calls");
            assertThat(replayed.usage()).contains(new Usage(58, 17, 75));
            assertThat(replayed.chunks()).extracting(StreamChunk::index).containsExactly(0, 1, 2, 3, 4, 5);
            assertThat(Cassette.of(replay.interactions()).toJson()).isEqualTo(file);
            assertThatAether(gateway).madeNoExternalProviderCalls();
        }
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);
    }

    @Test
    void aCassetteRecordedThroughOneProviderTypeReplaysInAGatewayConfiguredWithAnother() {
        openAiUpstream.enqueue(openAiAnswer("Refund approved"));
        try (CassetteSession recording = session("Neutral/fromOpenAiCompatible", CassetteMode.RECORD)) {
            AetherTestGateway.of(recording.provider(openAiCompatible("openai"))).chat("smart", "Can I get a refund?");
        }
        anthropicUpstream.enqueue(anthropicAnswer("Refund approved"));
        try (CassetteSession recording = session("Neutral/fromAnthropic", CassetteMode.RECORD)) {
            AetherTestGateway.of(recording.provider(anthropic("claude"))).chat("smart", "Can I get a refund?");
        }

        try (CassetteSession replay = session("Neutral/fromOpenAiCompatible", CassetteMode.REPLAY)) {
            AetherTestGateway onAnthropic = AetherTestGateway.of(replay.provider(anthropic("claude")));

            assertThat(onAnthropic.chat("smart", "Can I get a refund?").text()).isEqualTo("Refund approved");
            assertThatAether(onAnthropic).usedProvider("claude").madeNoExternalProviderCalls();
        }
        try (CassetteSession replay = session("Neutral/fromAnthropic", CassetteMode.REPLAY)) {
            AetherTestGateway onOpenAiCompatible = AetherTestGateway.of(replay.provider(openAiCompatible("openai")));

            assertThat(onOpenAiCompatible.chat("smart", "Can I get a refund?").text()).isEqualTo("Refund approved");
            assertThatAether(onOpenAiCompatible).usedProvider("openai").madeNoExternalProviderCalls();
        }
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);
        assertThat(anthropicUpstream.getRequestCount()).isEqualTo(1);
    }

    @Test
    void theRequestHalfOfACassetteIsTheSameWhicheverProviderTypeRecordedIt() throws IOException {
        openAiUpstream.enqueue(openAiAnswer("Refund approved"));
        try (CassetteSession recording = session("Neutral/a", CassetteMode.RECORD)) {
            AetherTestGateway.of(recording.provider(openAiCompatible("primary"))).chat("smart", "Can I get a refund?");
        }
        anthropicUpstream.enqueue(anthropicAnswer("Refund approved"));
        try (CassetteSession recording = session("Neutral/b", CassetteMode.RECORD)) {
            AetherTestGateway.of(recording.provider(anthropic("primary"))).chat("smart", "Can I get a refund?");
        }

        String untilTheResponse = fileOf("Neutral/a").substring(0, fileOf("Neutral/a").indexOf("\"response\""));

        assertThat(untilTheResponse).contains("\"request\"");
        assertThat(fileOf("Neutral/b")).startsWith(untilTheResponse);
    }

    @Test
    void aFailoverIsRecordedAndReplayedThroughTheRealRouter() {
        openAiUpstream.enqueue(new MockResponse().setResponseCode(503).setBody("{}"));
        anthropicUpstream.enqueue(anthropicAnswer("Answered by the fallback"));
        try (CassetteSession recording = session("FailoverTest/failsOver", CassetteMode.RECORD)) {
            AetherTestGateway gateway = AetherTestGateway.of(recording.provider(openAiCompatible("primary")), recording.provider(anthropic("fallback")));
            assertThat(gateway.chat("smart", "Can I get a refund?").text()).isEqualTo("Answered by the fallback");
        }

        try (CassetteSession replay = session("FailoverTest/failsOver", CassetteMode.REPLAY)) {
            AetherTestGateway gateway = AetherTestGateway.of(replay.provider("primary"), replay.provider("fallback"));

            assertThat(gateway.chat("smart", "Can I get a refund?").text()).isEqualTo("Answered by the fallback");
            assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
            replay.verifyAllInteractionsUsed();
        }
        assertThat(openAiUpstream.getRequestCount()).isEqualTo(1);
        assertThat(anthropicUpstream.getRequestCount()).isEqualTo(1);
    }

    @Test
    void theCheckedInSampleCassetteDrivesAToolConversationAStreamAndAFailover() {
        String systemPrompt = "You answer questions about orders.";
        String lookupOrder = "{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\",\"description\":\"Looks up an order by its number\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"integer\"}},\"required\":[\"id\"]}}}";
        ChatCompletionRequest question = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("system", systemPrompt), new ChatMessage("user", "Where is order 42?")),
                false, 0.2, List.of(lookupOrder), "\"auto\"");
        CassetteSession session = CassetteSession.builder()
                .store(CassetteStore.directory(Path.of("src/test/resources/aether-cassettes")))
                .name(Recorded.SAMPLE)
                .open();
        AetherTestGateway gateway = AetherTestGateway.of(session.provider("primary"), session.provider("fallback"));

        ChatResult toolCall = gateway.chat(question);
        ChatCompletionRequest followUp = new ChatCompletionRequest("gpt-4o", List.of(
                new ChatMessage("system", systemPrompt), new ChatMessage("user", "Where is order 42?"),
                toolCall.completion().choices().get(0).message(),
                new ChatMessage("tool", "{\"status\": \"shipping\", \"eta\": \"tomorrow\"}", List.of(), "call_1")), true);
        StreamResult answer = StreamResult.of(gateway.stream(followUp));
        ChatResult cancelled = gateway.chat("gpt-4o", "Cancel order 42");

        assertThat(toolCall.toolCalls()).containsExactly(new ToolCall("call_1", "function", "lookup_order", "{\"id\": 42}"));
        assertThat(answer.text()).isEqualTo("Order 42 ships tomorrow.");
        assertThat(answer.usage()).contains(new Usage(91, 6, 97));
        assertThat(cancelled.text()).isEqualTo("Order 42 is cancelled.");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
        session.verifyAllInteractionsUsed();
    }
}
