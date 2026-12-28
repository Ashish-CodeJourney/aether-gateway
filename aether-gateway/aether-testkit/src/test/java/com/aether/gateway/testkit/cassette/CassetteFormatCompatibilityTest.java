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
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.testkit.AetherTestGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The compatibility rule of ADR-036, held by fixtures that must never
 * change: a newer TestKit reads every older format version, and an older
 * TestKit refuses a newer one with a message naming both versions.
 *
 * <p>{@code aether-cassettes/frozen/v1-every-field.json} is a version 1
 * cassette using every field version 1 has. It stands for the cassettes
 * in other people's repositories. Do not edit or regenerate it, whatever
 * happens to the format: when a later format version changes how
 * cassettes are written, this test is what proves the old ones still
 * read. Its checksum is pinned below so that an edit cannot go unnoticed.
 */
class CassetteFormatCompatibilityTest {

    private static final String FROZEN_V1 = "frozen/v1-every-field";
    private static final String FROZEN_V1_SHA_256 = "bbf2c35412a7aa734bbc8a91069a36ab352a89ba65bcbddb45aca8403a2c00d2";

    /** The same for version 2, which has everything version 1 has and the four request parameters and ignored parameters. */
    private static final String FROZEN_V2 = "frozen/v2-every-field";
    private static final String FROZEN_V2_SHA_256 = "bb46e24f0dafd84dbf1857687ff8bfb81f6fce593d76f3596fe68313cc8dd06f";

    @ParameterizedTest
    @CsvSource({FROZEN_V1 + "," + FROZEN_V1_SHA_256, FROZEN_V2 + "," + FROZEN_V2_SHA_256})
    void aFrozenCassetteHasNotBeenEdited(String cassette, String checksum) throws NoSuchAlgorithmException {
        byte[] file = Recorded.resource(cassette).getBytes(StandardCharsets.UTF_8);

        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file)))
                .as(cassette + ".json must never change; add a new frozen file for a new format version instead")
                .isEqualTo(checksum);
    }

    @Test
    void aVersion2CassetteIsReadCompletelyByThisTestKit() {
        assertThat(Recorded.resource(FROZEN_V2)).startsWith("{\n  \"version\": 2,\n");

        assertThat(Cassette.parse(Recorded.resource(FROZEN_V2)).interactions()).isEqualTo(everyVersion2Field());
    }

    @Test
    void aVersion1CassetteIsReadCompletelyByThisTestKit() {
        assertThat(Recorded.resource(FROZEN_V1)).startsWith("{\n  \"version\": 1,\n");
        assertThat(Cassette.FORMAT_VERSION).isGreaterThanOrEqualTo(1);

        assertThat(Cassette.parse(Recorded.resource(FROZEN_V1)).interactions()).isEqualTo(everyVersion1Field());
    }

    @Test
    void aVersion1CassetteIsReplayedByThisTestKit() {
        CassetteSession session = CassetteSession.builder()
                .store(CassetteStore.directory(Path.of("src/test/resources/aether-cassettes")))
                .name(FROZEN_V1)
                .open();
        AetherTestGateway gateway = AetherTestGateway.of(session.provider("openai"));

        assertThat(gateway.chat(pictureQuestion()).completion()).isEqualTo(pictureAnswer().response());
        assertThat(session.unusedInteractions()).hasSize(everyVersion1Field().size() - 1);
    }

    @Test
    void aCassetteOfANewerVersionIsRefusedWithAMessageNamingBothVersions() {
        int newer = Cassette.FORMAT_VERSION + 1;

        assertThatThrownBy(() -> Cassette.parse("{\"version\": " + newer + ", \"format\": \"aether-cassette\", \"interactions\": [], \"later\": true}"))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Cassette format version " + newer + " is newer than this aether-testkit reads (version " + Cassette.FORMAT_VERSION
                        + "). Upgrade aether-testkit, or record the cassette again.");
    }

    @Test
    void thisTestKitWritesItsOwnVersion() {
        assertThat(Cassette.of(everyVersion1Field()).toJson()).startsWith("{\n  \"version\": " + Cassette.FORMAT_VERSION + ",\n");
    }

    private static ChatCompletionRequest pictureQuestion() {
        ChatMessage system = new ChatMessage("system", "Be brief.").withCacheControl(new CacheControl("ephemeral", "1h"));
        ChatMessage user = new ChatMessage("user", "What is in this picture?").withAttachments(List.of(
                Attachment.inline(Attachment.Kind.IMAGE, "image/png", "aGVsbG8="),
                Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.test/terms.pdf")));
        ChatMessage assistant = new ChatMessage("assistant", "", List.of(
                new ToolCall("call_1", "function", "describe", "{ \"detail\" : \"high\" }"),
                new ToolCall("call_2", "custom", "zoom", "2x")),
                null, null, List.of(ThinkingBlock.thinking("Look closely.", "sig-1"), ThinkingBlock.redacted("opaque")));
        ChatMessage tool = new ChatMessage("tool", "a cat \ud83d\ude00, \"quoted\"\n\ttabbed \u00e9", List.of(), "call_1");
        return new ChatCompletionRequest(
                "smart", List.of(system, user, assistant, tool), false, 0.7,
                List.of("{\"function\":{\"name\":\"describe\",\"parameters\":{\"type\":\"object\"}},\"type\":\"function\"}"),
                "{\"function\":{\"name\":\"describe\"},\"type\":\"function\"}",
                new ThinkingConfig(2048), new GenerationOptions(256, List.of("END", "STOP"), 0.9, 40, 7L),
                new ResponseFormat.JsonSchema("answer", "{\"properties\":{\"animal\":{\"type\":\"string\"}},\"type\":\"object\"}", true));
    }

    private static ProviderResponse.Completion pictureAnswer() {
        ChatMessage message = new ChatMessage("assistant", "", List.of(new ToolCall("call_9", "function", "lookup_order", "{\"id\":42,\n \"note\":\"\u00e9\"}")),
                null, null, List.of(ThinkingBlock.thinking("Order numbers are integers.", "sig")));
        return new ProviderResponse.Completion(
                new ChatCompletionResponse("chatcmpl-9", "chat.completion", 1_766_700_123L, "gpt-4o-2024-08-06",
                        List.of(new ChatCompletionChoice(0, message, "tool_calls"), new ChatCompletionChoice(1, new ChatMessage("assistant", "a cat"), "stop")),
                        Usage.withCache(10, 5, 100, 900)),
                "openai", 2, List.of("fallback"));
    }

    private static List<RecordedInteraction> everyVersion2Field() {
        GenerationOptions options = GenerationOptions.NONE.withFrequencyPenalty(0.5).withPresencePenalty(-0.25)
                .withLogitBias(Map.of("42", 5, "50256", -100)).withParallelToolCalls(false);
        List<RecordedInteraction> added = List.of(
                new RecordedInteraction.Chat("gemini", Recorded.ask("Hello").withOptions(options), Recorded.answer("hi"), Duration.ZERO,
                        Set.of(RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)),
                new RecordedInteraction.Stream("anthropic", Recorded.askStreaming("Hello").withOptions(options), Recorded.chunks("hi"),
                        new StreamEnd.Completed(), List.of(), Set.of(RequestParameter.FREQUENCY_PENALTY)));
        return Stream.concat(everyVersion1Field().stream(), added.stream()).toList();
    }

    private static List<RecordedInteraction> everyVersion1Field() {
        ChatCompletionRequest jsonQuestion = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Answer in JSON")), false, null,
                List.of(), "\"required\"", null, new GenerationOptions(null, List.of(), null, null, null), new ResponseFormat.JsonObject());
        List<StreamChunk> chunks = List.of(
                StreamChunk.thinking("c1", 0, ThinkingBlock.thinking("Let me look", null)),
                new StreamChunk("c1", 1, "Let me ", false),
                new StreamChunk("c1", 2, null, false, List.of(new ToolCallDelta(0, "call_1", "lookup_order", "")), null),
                new StreamChunk("c1", 3, null, false, List.of(new ToolCallDelta(0, null, null, "{\"id\""), new ToolCallDelta(1, "call_2", "zoom", "2")), null),
                new StreamChunk("c1", 4, "", true, List.of(), "tool_calls", Usage.withCache(12, 9, 3, 4)));
        List<StreamChunk> twoWords = List.of(new StreamChunk("c2", 0, "one ", false), new StreamChunk("c2", 1, "two ", false));
        return List.of(
                new RecordedInteraction.Chat("openai", pictureQuestion(), pictureAnswer(), Duration.ofMillis(812)),
                new RecordedInteraction.Chat("openai", jsonQuestion,
                        new ProviderResponse.ProviderError("provider_error", "Provider openai returned HTTP 429", 429, true, 3, List.of("anthropic", "local")),
                        Duration.ZERO),
                new RecordedInteraction.Chat("local", Recorded.ask("Hello"),
                        new ProviderResponse.Completion(new ChatCompletionResponse(null, null, 0, null,
                                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), null)), null)),
                        Duration.ZERO),
                new RecordedInteraction.Stream("anthropic", Recorded.askStreaming("Where is order 42?"), chunks, new StreamEnd.Completed(),
                        List.of(Duration.ofMillis(120), Duration.ofMillis(30), Duration.ZERO, Duration.ofMillis(45), Duration.ofMillis(5))),
                new RecordedInteraction.Stream("anthropic", Recorded.askStreaming("a"), twoWords, new StreamEnd.Cancelled(), List.of()),
                new RecordedInteraction.Stream("anthropic", Recorded.askStreaming("b"), twoWords,
                        new StreamEnd.ProviderFailure(200, "provider_error", "connection lost", false), List.of()),
                new RecordedInteraction.Stream("anthropic", Recorded.askStreaming("c"), List.of(),
                        new StreamEnd.OtherFailure("java.io.IOException", "Unexpected character"), List.of()),
                new RecordedInteraction.Embedding("openai", new EmbeddingRequest("text-embedding-3-small", List.of("refund policy", "shipping"), 3),
                        new EmbeddingOutcome.Success(new EmbeddingResponse("text-embedding-3-small",
                                List.of(new Embedding(0, List.of(0.25f, -0.5f, 1.0e-5f)), new Embedding(1, List.of(0.1f, 0.2f, 0.3f))), 5),
                                "openai", "text-embedding-3-small-2024", 2, List.of("local")),
                        Duration.ofMillis(64)),
                new RecordedInteraction.Embedding("local", new EmbeddingRequest("text-embedding-3-small", List.of("x"), null),
                        EmbeddingOutcome.unsupportedBy("local"), Duration.ZERO));
    }
}
