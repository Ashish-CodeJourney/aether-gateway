package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.cassette.Recorded.liveStream;
import static com.aether.gateway.testkit.cassette.Recorded.read;
import static java.util.Base64.getEncoder;
import static java.util.Base64.getUrlEncoder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Which runs of a secret's characters may be in a cassette: under 12 in a row, and under 6 in the text of an error. */
class CassetteSecretPartsTest {

    private static final String KEY = "zq7Kp2Vx9LmTr4Wb8NdYc3Hf6JgS1aEuQoXi5RtZ";
    private static final String WITH_SIGNS = "AbCdEf12/GhIjKl34MnOp+QrStUv56/WxYz7890";
    private static final RecordingEnvironment DEVELOPER_MACHINE = RecordingEnvironment.of(key -> null, key -> null);

    private static String written(Redaction redaction, Consumer<CassetteSession> use) {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession session = CassetteSession.builder().store(store).name("parts").mode(CassetteMode.RECORD).environment(DEVELOPER_MACHINE)
                .redaction(redaction).open()) {
            use.accept(session);
        }
        return store.read("parts").orElseThrow();
    }

    private static String written(String secret, Consumer<CassetteSession> use) {
        return written(Redaction.defaults().withoutPii().secrets(secret), use);
    }

    private static String writtenAnswer(String secret, String answer) {
        return written(secret, session -> session.chat("p", Recorded.ask("hi"), () -> Recorded.answer(answer)));
    }

    private static String writtenError(String secret, String message) {
        return written(secret, session -> session.chat("p", Recorded.ask("hi"), () -> new ProviderResponse.ProviderError("upstream_error", message, 500, false)));
    }

    private static List<String> inPieces(String text) {
        return IntStream.iterate(0, at -> at < text.length(), at -> at + 4).mapToObj(at -> text.substring(at, Math.min(text.length(), at + 4))).toList();
    }

    /** The longest run of the secret's characters that the cassette still holds. */
    private static int longestRunOf(String secret, String cassette) {
        String text = cassette.toLowerCase(Locale.ROOT);
        String sought = secret.toLowerCase(Locale.ROOT);
        return IntStream.range(0, sought.length()).map(from -> {
            int length = 0;
            while (from + length < sought.length() && text.contains(sought.substring(from, from + length + 1))) {
                length++;
            }
            return length;
        }).max().orElse(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abcdefghijklmnopqrst:uvwxyz123456789A", "123456|AbCdEfGhIjKlMnOpQrStUvWxYz0123456789",
            "abcdefghijklmnopqrstuvwxyz|0123456789ABCDEFGH"})
    void aSecretThatAlsoLooksLikeAShorterKeyIsMaskedToItsEnd(String secret) {
        String header = "curl -H 'Authorization: Bearer " + secret + "' now";

        assertThat(writtenAnswer(secret, header)).containsPattern("Authorization: (Bearer )?\\[SECRET_1]' now");
        assertThat(writtenError(secret, header)).containsPattern("Authorization: (Bearer )?\\[SECRET_1]' now");
        assertThat(written(secret, session -> session.chat("p", Recorded.ask(header), () -> Recorded.answer("ok")))).containsPattern("Authorization: (Bearer )?\\[SECRET_1]' now");
    }

    /** Every character of the text is another one, so each can be told apart in what is left. */
    @RepeatedTest(50)
    void whereMaskedValuesOverlapEveryCharacterOfEachIsMasked(RepetitionInfo repetition) {
        Random random = new Random(repetition.getCurrentRepetition());
        String text = IntStream.range(0, 60).mapToObj(at -> Character.toString(0x4E00 + at)).collect(Collectors.joining());
        BitSet covered = new BitSet();
        Redaction redaction = Redaction.defaults();
        for (int value = 0; value < 6; value++) {
            int from = random.nextInt(50);
            int to = from + 6 + random.nextInt(Math.min(20, 55 - from));
            covered.set(from, Math.min(to, 60));
            String chosen = text.substring(from, Math.min(to, 60));
            redaction = random.nextBoolean() ? redaction.secrets(chosen) : redaction.pattern("LABEL" + value, Pattern.compile(Pattern.quote(chosen)));
        }

        String cassette = written(redaction, session -> read(session.stream("p", Recorded.askStreaming(text),
                () -> liveStream(Recorded.chunks(inPieces(text).toArray(String[]::new)), null))));

        String left = IntStream.range(0, 60).filter(at -> !covered.get(at)).mapToObj(at -> text.substring(at, at + 1)).collect(Collectors.joining());
        assertThat(cassette.codePoints().filter(character -> character >= 0x4E00 && character < 0x4E00 + 60).mapToObj(Character::toString)
                .collect(Collectors.joining())).isEqualTo(left + left);
    }

    static Stream<String> spellings() {
        String quoted = "{\"key\":\"" + WITH_SIGNS.replace("/", "\\/") + "\"}";
        return Stream.of(
                WITH_SIGNS,
                WITH_SIGNS.toUpperCase(Locale.ROOT),
                "http://x?key=" + URLEncoder.encode(WITH_SIGNS, StandardCharsets.UTF_8),
                "http://x?key=" + URLEncoder.encode(WITH_SIGNS, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT) + "&more=1",
                quoted,
                Json.quote(quoted),
                Json.quote("http://x?key=" + URLEncoder.encode(WITH_SIGNS, StandardCharsets.UTF_8)),
                getEncoder().encodeToString(WITH_SIGNS.getBytes(StandardCharsets.UTF_8)),
                getUrlEncoder().withoutPadding().encodeToString(WITH_SIGNS.getBytes(StandardCharsets.UTF_8)),
                "Authorization: Basic " + basic("user:" + WITH_SIGNS),
                "Authorization: Basic " + basic(":" + WITH_SIGNS),
                "Authorization: Basic " + basic("ab:" + WITH_SIGNS),
                "authorization=basic%20" + URLEncoder.encode(basic("someone@example:" + WITH_SIGNS + ":x"), StandardCharsets.UTF_8),
                "Basic " + basic("user:" + WITH_SIGNS.substring(9, 24)));
    }

    private static String basic(String credentials) {
        return getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @MethodSource("spellings")
    void aSecretIsFoundHoweverItIsWritten(String spelling) {
        List<String> encodings = Stream.of("user:", ":", "ab:", "someone@example:", "").map(before -> basic(before + WITH_SIGNS)).toList();
        for (String cassette : List.of(
                writtenAnswer(WITH_SIGNS, spelling), writtenError(WITH_SIGNS, spelling),
                written(WITH_SIGNS, session -> session.chat("p", Recorded.ask(spelling), () -> Recorded.answer("ok"))))) {
            assertThat(cassette).contains("[SECRET_1]");
            assertThat(longestRunOf(WITH_SIGNS, cassette)).isLessThan(6);
            encodings.forEach(encoded -> assertThat(longestRunOf(encoded, cassette)).as(encoded).isLessThan(12));
        }
    }

    @Test
    void aRunOfTwelveFromAnywhereInASecretIsMaskedAndAShorterOneIsNot() {
        for (int from = 0; from + 12 <= KEY.length(); from++) {
            String run = KEY.substring(from, from + 12);

            assertThat(writtenAnswer(KEY, "(" + run + ")")).contains("([SECRET_1])");
            assertThat(writtenAnswer(KEY, "(" + run.substring(1) + ")")).contains(run.substring(1));
        }
    }

    @Test
    void inTheTextOfAnErrorARunOfSixIsMaskedAndTheLastFourAProviderShowsAreNot() {
        for (int from = 0; from + 6 <= KEY.length(); from++) {
            String run = KEY.substring(from, from + 6);

            assertThat(writtenError(KEY, "bad key ..." + run + "...")).contains("...[SECRET_1]...");
        }
        assertThat(writtenError(KEY, "bad key " + KEY.substring(0, 5) + "****" + KEY.substring(36))).contains("zq7Kp****5RtZ");
    }

    @Test
    void aStreamedPartOfASecretIsMaskedAcrossTheChunksInEveryField() {
        String part = KEY.substring(3, 37);
        List<StreamChunk> chunks = new ArrayList<>();
        inPieces(part).forEach(piece -> chunks.add(new StreamChunk("c", chunks.size(), piece, false)));
        inPieces("{\"key\":\"" + part + "\"}").forEach(piece ->
                chunks.add(new StreamChunk("c", chunks.size(), null, false, List.of(new ToolCallDelta(0, "call_1", "use", piece)), null)));
        inPieces(part).forEach(piece ->
                chunks.add(new StreamChunk("c", chunks.size(), null, false, List.of(), null, null, new ThinkingBlock("thinking", piece, null, null))));
        inPieces(part).forEach(piece ->
                chunks.add(new StreamChunk("c", chunks.size(), null, false, List.of(), null, null, new ThinkingBlock("thinking", null, piece, null))));
        chunks.add(new StreamChunk("c", chunks.size(), "", true));

        String cassette = written(KEY, session -> read(session.stream("p", Recorded.askStreaming("hi"), () -> liveStream(chunks, null))));

        RecordedInteraction.Stream stored = (RecordedInteraction.Stream) Cassette.parse(cassette).interactions().getFirst();
        assertThat(stored.chunks().stream().map(StreamChunk::deltaContent).filter(text -> text != null).collect(Collectors.joining())).isEqualTo("[SECRET_1]");
        assertThat(stored.chunks().stream().flatMap(chunk -> chunk.toolCallDeltas().stream()).map(ToolCallDelta::argumentsFragment)
                .collect(Collectors.joining())).isEqualTo("{\"key\":\"[SECRET_1]\"}");
        assertThat(stored.chunks().stream().map(StreamChunk::thinkingDelta).filter(block -> block != null)
                .map(block -> (block.thinking() == null ? "" : block.thinking()) + "|" + (block.signature() == null ? "" : block.signature()))
                .collect(Collectors.joining())).containsPattern("\\[SECRET_1]\\|").containsPattern("\\|\\[SECRET_1]");
    }

    @Test
    void theErrorOfAStreamLosesRunsOfSixToo() {
        String cassette = written(KEY, session -> read(session.stream("p", Recorded.askStreaming("hi"),
                () -> liveStream(List.of(), new ProviderStreamException(500, "upstream_error", "key ..." + KEY.substring(10, 17), true)))));

        assertThat(cassette).contains("key ...[SECRET_1]");
    }

    /** What the last check is for: masking changes text, and none of these is text. */
    @Test
    void aPartOfASecretWhereNothingIsMaskedRefusesTheFileAndIsNotRepeated() {
        String part = KEY.substring(10, 24);
        List<Consumer<CassetteSession>> places = List.of(
                session -> session.chat("p", Recorded.ask("model-" + part, "hi"), () -> Recorded.answer("ok")),
                session -> session.chat(part, Recorded.ask("hi"), () -> Recorded.answer("ok")),
                session -> session.chat("p", Recorded.ask("hi"), () -> new ProviderResponse.ProviderError("code_" + part, "no", 500, false)),
                session -> session.chat("p", new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, null,
                        List.of("{\"type\":\"function\",\"function\":{\"name\":\"" + part + "\"}}")), () -> Recorded.answer("ok")));

        places.forEach(place -> assertThatThrownBy(() -> written(KEY, place)).isInstanceOf(CassetteSecretException.class)
                .hasMessageContaining("part of a configured secret value")
                .satisfies(refusal -> assertThat(longestRunOf(KEY, refusal.getMessage())).isLessThan(6)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"system", "assistant", "function", "user-1", "stop-1", "customer", "gpt-4o-1", "find_it", "object", "string", "primary"})
    void aSecretThatIsAlsoAWordOfTheFormatDoesNotTouchTheFormat(String secret) {
        ChatCompletionRequest request = new ChatCompletionRequest("gpt-4o-1", List.of(
                new ChatMessage("system", "Be kind to " + secret + "."), new ChatMessage("user", "x"),
                new ChatMessage("assistant", "", List.of(new ToolCall("call_1", "function", "find_it", "{\"customer\":\"" + secret + "\"}")), null),
                new ChatMessage("tool", "found", List.of(), "call_1")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"find_it\",\"description\":\"Finds " + secret + "\","
                        + "\"parameters\":{\"type\":\"object\",\"properties\":{\"customer\":{\"type\":\"string\"},"
                        + "\"description\":{\"type\":\"string\",\"default\":\"" + secret + "\"}},\"required\":[\"customer\"]}}}"));

        RecordedInteraction.Chat stored = (RecordedInteraction.Chat) Cassette.parse(written(secret,
                session -> session.chat("primary", request, () -> Recorded.answer("Dear " + secret)))).interactions().getFirst();

        assertThat(stored.provider()).isEqualTo("primary");
        assertThat(stored.request().model()).isEqualTo("gpt-4o-1");
        assertThat(stored.request().messages()).extracting(ChatMessage::role).containsExactly("system", "user", "assistant", "tool");
        assertThat(stored.request().messages().getFirst().content()).isEqualTo("Be kind to [SECRET_1].");
        assertThat(stored.request().messages().get(2).toolCalls()).containsExactly(
                new ToolCall("call_1", "function", "find_it", "{\"customer\":\"[SECRET_1]\"}"));
        assertThat(stored.request().tools().getFirst()).contains("\"name\":\"find_it\"", "\"description\":\"Finds [SECRET_1]\"", "\"type\":\"object\"",
                "\"customer\":{\"type\":\"string\"}", "\"default\":\"[SECRET_1]\"", "\"required\":[\"customer\"]");
        assertThat(((ProviderResponse.Completion) stored.response()).response().choices().getFirst()).satisfies(choice -> {
            assertThat(choice.message().role()).isEqualTo("assistant");
            assertThat(choice.message().content()).isEqualTo("Dear [SECRET_1]");
            assertThat(choice.finishReason()).isEqualTo("stop");
        });
    }
}
