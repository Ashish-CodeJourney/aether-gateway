package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Cassette format v1 (ADR-036): what a cassette file looks like, and which files a reader accepts. */
class CassetteFormatTest {

    private static Cassette rewritten(Cassette cassette) {
        return Cassette.parse(cassette.toJson());
    }

    private static String v1(String interactions) {
        return "{\"version\": 1, \"format\": \"aether-cassette\", \"interactions\": [" + interactions + "]}";
    }

    @Test
    void theCheckedInSampleIsWrittenBackByteForByte() {
        String sample = Recorded.resource(Recorded.SAMPLE);

        Cassette cassette = Cassette.parse(sample);

        assertThat(cassette.interactions()).hasSize(4);
        assertThat(cassette.toJson()).isEqualTo(sample);
    }

    @Test
    void aCassetteIsPrettyPrintedWithItsVersionFirstAndFieldsInAFixedOrder() {
        Cassette cassette = Cassette.of(List.of(Recorded.chat("Can I get a refund?", "Refund approved")));

        assertThat(cassette.toJson()).isEqualTo("""
                {
                  "version": 2,
                  "format": "aether-cassette",
                  "interactions": [
                    {
                      "provider": "primary",
                      "operation": "chat",
                      "request": {
                        "model": "gpt-4o",
                        "messages": [
                          { "role": "user", "content": "Can I get a refund?" }
                        ]
                      },
                      "response": {
                        "id": "chatcmpl-1",
                        "object": "chat.completion",
                        "created": 1766700000,
                        "model": "gpt-4o-2024-08-06",
                        "choices": [
                          {
                            "index": 0,
                            "message": { "role": "assistant", "content": "Refund approved" },
                            "finishReason": "stop"
                          }
                        ],
                        "usage": { "promptTokens": 9, "completionTokens": 3, "totalTokens": 12 }
                      }
                    }
                  ]
                }
                """);
    }

    @Test
    void anEmptyCassetteIsStillAValidFile() {
        assertThat(Cassette.of(List.of()).toJson()).isEqualTo("""
                {
                  "version": 2,
                  "format": "aether-cassette",
                  "interactions": []
                }
                """);
        assertThat(rewritten(Cassette.of(List.of())).interactions()).isEmpty();
    }

    @Test
    void everyFieldOfARequestSurvivesTheFile() {
        ChatMessage system = new ChatMessage("system", "Be brief.").withCacheControl(new CacheControl("ephemeral", "1h"));
        ChatMessage user = new ChatMessage("user", "What is in this picture?").withAttachments(List.of(
                Attachment.inline(Attachment.Kind.IMAGE, "image/png", "aGVsbG8="),
                Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.test/terms.pdf")));
        ChatMessage assistant = new ChatMessage("assistant", "", List.of(new ToolCall("call_1", "function", "describe", "{ \"detail\" : \"high\" }")),
                null, null, List.of(ThinkingBlock.thinking("Look closely.", "sig-1"), ThinkingBlock.redacted("opaque")));
        ChatMessage tool = new ChatMessage("tool", "a cat", List.of(), "call_1");
        ChatCompletionRequest request = new ChatCompletionRequest(
                "smart", List.of(system, user, assistant, tool), false, 0.7,
                List.of("{\"function\":{\"name\":\"describe\",\"parameters\":{\"type\":\"object\"}},\"type\":\"function\"}"),
                "{\"function\":{\"name\":\"describe\"},\"type\":\"function\"}",
                new ThinkingConfig(2048), new GenerationOptions(256, List.of("END", "STOP"), 0.9, 40, 7L),
                new ResponseFormat.JsonSchema("answer", "{\"properties\":{\"animal\":{\"type\":\"string\"}},\"type\":\"object\"}", true));
        RecordedInteraction.Chat recorded = Recorded.chat("openai", request, Recorded.answer("a cat"));

        assertThat(rewritten(Cassette.of(List.of(recorded))).interactions()).containsExactly(recorded);
    }

    @Test
    void toolDefinitionsAreStoredAsReadableJsonWithSortedKeys() {
        ChatCompletionRequest request = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hi")), false, null,
                List.of("{ \"type\": \"function\", \"function\": { \"name\": \"lookup\" } }", "not json"), "\"required\"");

        Cassette read = rewritten(Cassette.of(List.of(Recorded.chat("primary", request, Recorded.answer("hello")))));

        ChatCompletionRequest stored = ((RecordedInteraction.Chat) read.interactions().get(0)).request();
        assertThat(stored.tools()).containsExactly("{\"function\":{\"name\":\"lookup\"},\"type\":\"function\"}", "\"not json\"");
        assertThat(stored.toolChoice()).isEqualTo("\"required\"");
        assertThat(read.toJson())
                .contains("""
                                  "tools": [
                                    {
                                      "function": { "name": "lookup" },
                                      "type": "function"
                                    },
                                    "not json"
                                  ],
                                  "toolChoice": "required"
                          """);
    }

    @Test
    void everyFieldOfAnAnswerSurvivesTheFile() {
        ChatMessage message = new ChatMessage("assistant", "", List.of(new ToolCall("call_9", "function", "lookup_order", "{\"id\":42,\n \"note\":\"é\\u00e9\"}")),
                null, null, List.of(ThinkingBlock.thinking("Order numbers are integers.", "sig")));
        ProviderResponse.Completion completion = new ProviderResponse.Completion(
                new ChatCompletionResponse("chatcmpl-9", "chat.completion", 1_766_700_123L, "gpt-4o-2024-08-06",
                        List.of(new ChatCompletionChoice(0, message, "tool_calls")), Usage.withCache(10, 5, 100, 900)),
                "primary", 2, List.of("fallback"));
        ProviderResponse.ProviderError error = new ProviderResponse.ProviderError("provider_error", "Provider primary returned HTTP 429", 429, true);
        ProviderResponse.Completion bare = new ProviderResponse.Completion(new ChatCompletionResponse(null, null, 0, null,
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), null)), null));
        List<RecordedInteraction> interactions = List.of(
                Recorded.chat("primary", Recorded.ask("Where is order 42?"), completion),
                Recorded.chat("primary", Recorded.ask("And 43?"), error),
                Recorded.chat("primary", Recorded.ask("Hello"), bare));

        assertThat(rewritten(Cassette.of(interactions)).interactions()).isEqualTo(interactions);
    }

    @Test
    void aStreamKeepsItsChunksInOrderWithToolCallFragmentsUsageAndThinking() {
        List<StreamChunk> chunks = List.of(
                StreamChunk.thinking("c1", 0, ThinkingBlock.thinking("Let me look", null)),
                new StreamChunk("c1", 1, null, false, List.of(new ToolCallDelta(0, "call_1", "lookup_order", "")), null),
                new StreamChunk("c1", 2, null, false, List.of(new ToolCallDelta(0, null, null, "{\"id\"")), null),
                new StreamChunk("c1", 3, null, false, List.of(new ToolCallDelta(0, null, null, ":42}")), null),
                new StreamChunk("c1", 4, "", true, List.of(), "tool_calls", new Usage(12, 9, 21)));
        RecordedInteraction.Stream recorded = new RecordedInteraction.Stream(
                "primary", Recorded.askStreaming("Where is order 42?"), chunks, new StreamEnd.Completed(), List.of());

        Cassette read = rewritten(Cassette.of(List.of(recorded)));

        assertThat(read.interactions()).containsExactly(recorded);
        assertThat(read.toJson()).contains("""
                      "chunks": [
                        {
                          "id": "c1",
                          "index": 0,
                          "content": "",
                          "thinking": { "type": "thinking", "thinking": "Let me look" }
                        },
                        {
                          "id": "c1",
                          "index": 1,
                          "toolCalls": [
                            { "index": 0, "id": "call_1", "name": "lookup_order", "arguments": "" }
                          ]
                        },
                """);
    }

    @Test
    void aStreamRemembersHowItEnded() {
        List<StreamChunk> twoWords = List.of(new StreamChunk("c1", 0, "one ", false), new StreamChunk("c1", 1, "two ", false));
        List<RecordedInteraction> interactions = List.of(
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("a"), twoWords,
                        new StreamEnd.ProviderFailure(200, "provider_error", "connection lost", false), List.of()),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("b"), List.of(),
                        new StreamEnd.ProviderFailure(503, "provider_error", "Provider primary returned HTTP 503", true), List.of()),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("c"), twoWords,
                        new StreamEnd.OtherFailure("tools.jackson.core.exc.StreamReadException", "Unexpected character"), List.of()),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("d"), twoWords, new StreamEnd.Cancelled(), List.of()));

        Cassette read = rewritten(Cassette.of(interactions));

        assertThat(read.interactions()).isEqualTo(interactions);
        assertThat(read.toJson())
                .contains("""
                              "end": "failed",
                              "error": { "code": "provider_error", "message": "connection lost", "status": 200, "retryable": false }
                        """)
                .contains("""
                              "end": "failed",
                              "error": { "exception": "tools.jackson.core.exc.StreamReadException", "message": "Unexpected character" }
                        """)
                .contains("\"end\": \"cancelled\"");
    }

    @Test
    void embeddingsAreStoredWithEachVectorOnOneLine() {
        RecordedInteraction.Embedding success = new RecordedInteraction.Embedding(
                "primary", new EmbeddingRequest("text-embedding-3-small", List.of("refund policy", "shipping"), 3),
                new EmbeddingOutcome.Success(new EmbeddingResponse("text-embedding-3-small",
                        List.of(new Embedding(0, List.of(0.25f, -0.5f, 1.0e-5f)), new Embedding(1, List.of(0.1f, 0.2f, 0.3f))), 5)),
                Duration.ZERO);
        RecordedInteraction.Embedding failure = new RecordedInteraction.Embedding(
                "primary", new EmbeddingRequest("text-embedding-3-small", List.of("x"), null),
                EmbeddingOutcome.unsupportedBy("primary"), Duration.ZERO);

        Cassette read = rewritten(Cassette.of(List.of(success, failure)));

        assertThat(read.interactions()).containsExactly(success, failure);
        assertThat(read.toJson()).contains("""
                              "request": {
                                "model": "text-embedding-3-small",
                                "inputs": ["refund policy", "shipping"],
                                "dimensions": 3
                              },
                              "response": {
                                "model": "text-embedding-3-small",
                                "data": [
                                  {
                                    "index": 0,
                                    "vector": [0.25, -0.5, 1.0E-5]
                                  },
                                  {
                                    "index": 1,
                                    "vector": [0.1, 0.2, 0.3]
                                  }
                                ],
                                "promptTokens": 5
                              }
                        """);
    }

    @Test
    void timingsAreWrittenOnlyWhenTheyWereRecorded() {
        RecordedInteraction.Chat timedChat = new RecordedInteraction.Chat("primary", Recorded.ask("a"), Recorded.answer("b"), Duration.ofMillis(812));
        RecordedInteraction.Stream timedStream = new RecordedInteraction.Stream("primary", Recorded.askStreaming("c"),
                Recorded.chunks("one ", "two"), new StreamEnd.Completed(),
                List.of(Duration.ofMillis(300), Duration.ofMillis(20), Duration.ofMillis(5)));

        Cassette timed = Cassette.of(List.of(timedChat, timedStream));
        Cassette untimed = Cassette.of(List.of(Recorded.chat("a", "b"), Recorded.stream("c", "one ", "two")));

        assertThat(rewritten(timed).interactions()).containsExactly(timedChat, timedStream);
        assertThat(timed.toJson()).contains("\"latencyMs\": 812").contains("\"delaysMs\": [300, 20, 5]");
        assertThat(untimed.toJson()).doesNotContain("latencyMs").doesNotContain("delaysMs");
    }

    @Test
    void aCassetteWrittenInANewerFormatIsRefusedAndSaysWhatToDo() {
        assertThatThrownBy(() -> Cassette.parse("{\"version\": 3, \"format\": \"aether-cassette\", \"interactions\": [], \"tapes\": {}}"))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Cassette format version 3 is newer than this aether-testkit reads (version 2). "
                        + "Upgrade aether-testkit, or record the cassette again.");
    }

    @Test
    void aFileThatIsNotACassetteIsRefused() {
        assertThatThrownBy(() -> Cassette.parse("{\"interactions\": []}"))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Not an Aether cassette: the \"version\" field is missing.");
        assertThatThrownBy(() -> Cassette.parse("{\"version\": 1, \"format\": \"vcr\", \"interactions\": []}"))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Not an Aether cassette: \"format\" is \"vcr\", expected \"aether-cassette\".");
        assertThatThrownBy(() -> Cassette.parse("{\"version\": 0, \"format\": \"aether-cassette\", \"interactions\": []}"))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Cassette format version 0 is not valid: versions start at 1.");
        assertThatThrownBy(() -> Cassette.parse("[1, 2"))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessageStartingWith("Not valid JSON: ");
    }

    @Test
    void anUnknownFieldInAKnownVersionIsAnErrorNotSilentlyDropped() {
        String withComment = v1("""
                {"provider": "primary", "operation": "chat",
                 "request": {"model": "gpt-4o", "messages": [{"role": "user", "content": "hi"}], "comment": "added by hand"},
                 "error": {"code": "provider_error", "message": "down", "status": 503, "retryable": true}}""");

        assertThatThrownBy(() -> Cassette.parse(withComment))
                .isInstanceOf(CassetteFormatException.class)
                .satisfies(refused -> assertThat(withoutPosition(refused)).isEqualTo("Unknown field \"comment\" at interactions[0].request. Cassette format version 1 has no such field; "
                        + "a format that adds one carries a higher version."));
    }

    @Test
    void aMissingOrMistypedFieldIsNamedWithItsPath() {
        assertThatThrownBy(() -> Cassette.parse(v1("""
                {"provider": "primary", "operation": "chat", "request": {"model": "gpt-4o", "messages": [{"role": "user"}]},
                 "error": {"code": "provider_error", "message": "down", "status": 503, "retryable": true}}""")))
                .isInstanceOf(CassetteFormatException.class)
                .satisfies(refused -> assertThat(withoutPosition(refused)).isEqualTo("Missing field \"content\" at interactions[0].request.messages[0]."));
        assertThatThrownBy(() -> Cassette.parse(v1("""
                {"provider": "primary", "operation": "chat", "request": {"model": "gpt-4o", "messages": "hi"},
                 "error": {"code": "provider_error", "message": "down", "status": 503, "retryable": true}}""")))
                .isInstanceOf(CassetteFormatException.class)
                .satisfies(refused -> assertThat(withoutPosition(refused)).isEqualTo("Field \"messages\" at interactions[0].request must be an array."));
        assertThatThrownBy(() -> Cassette.parse(v1("""
                {"provider": "primary", "operation": "fax", "request": {"model": "gpt-4o", "messages": []}}""")))
                .isInstanceOf(CassetteFormatException.class)
                .satisfies(refused -> assertThat(withoutPosition(refused)).isEqualTo("Field \"operation\" at interactions[0] must be one of chat, stream, embedding, but is \"fax\"."));
        assertThatThrownBy(() -> Cassette.parse(v1("""
                {"provider": "primary", "operation": "chat", "request": {"model": "gpt-4o", "messages": [{"role": "user", "content": "hi"}]}}""")))
                .isInstanceOf(CassetteFormatException.class)
                .satisfies(refused -> assertThat(withoutPosition(refused)).isEqualTo("A chat interaction needs either \"response\" or \"error\" at interactions[0]."));
    }

    /** The message without its line and column, which CassetteJsonConformanceTest pins. */
    private static String withoutPosition(Throwable refused) {
        return refused.getMessage().replaceFirst(" \\(line \\d+, column \\d+\\)", "");
    }
}
