package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.cassette.Recorded.answer;
import static com.aether.gateway.testkit.cassette.Recorded.ask;
import static com.aether.gateway.testkit.cassette.Recorded.liveStream;
import static com.aether.gateway.testkit.cassette.Recorded.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Whatever the secrets are, a recording can be replayed, and JSON is still the same JSON with values masked. */
class CassetteMaskingRoundTripTest {

    private final CassetteStore store = CassetteStore.inMemory();

    private CassetteSession session(CassetteMode mode, Redaction redaction) {
        return CassetteSession.builder().store(store).name("trip").mode(mode).redaction(redaction).answeringAsReplayed()
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
    }

    private static String textOf(ProviderResponse response) {
        return ((ProviderResponse.Completion) response).response().choices().getFirst().message().content();
    }

    private String recordAndReplay(Redaction redaction, ChatCompletionRequest request, String answer) {
        String given;
        try (CassetteSession recording = session(CassetteMode.RECORD, redaction)) {
            given = textOf(recording.chat("p", request, () -> answer(answer)));
        }
        assertThat(textOf(session(CassetteMode.REPLAY, redaction).chat("p", request, () -> answer("never")))).isEqualTo(given);
        return given;
    }

    private String recordedQuestion() {
        return ((RecordedInteraction.Chat) Cassette.parse(store.read("trip").orElseThrow()).interactions().getFirst()).request().messages().getFirst().content();
    }

    private static final String PERSONAL = "write to bob@example.com, card 4111 1111 1111 1111, from 192.168.10.20";

    @ParameterizedTest
    @ValueSource(strings = {"secret", "SECRET", "credit", "email_", "[EMAIL", "address", "EMAIL_1", "CARD_1]", "1], card", "REDACTED"})
    void aSecretThatIsPartOfAPlaceholderDoesNotKeepTheCassetteFromReplaying(String secret) {
        recordAndReplay(Redaction.defaults().secrets(secret, "walrus-parade"), ask(PERSONAL + " and a " + secret + " and walrus-parade"), "ok " + secret);

        assertThat(recordedQuestion()).isEqualTo("write to [EMAIL_1], card [CREDIT_CARD_1], from [IP_ADDRESS_1] and a [SECRET_1] and [SECRET_2]");
    }

    @Test
    void aPlaceholderInARequestIsNotSearched() {
        recordAndReplay(Redaction.defaults().secrets("secret").pattern("WORD", Pattern.compile("EMAIL|_1")),
                ask("I am [EMAIL_1], my card is [CREDIT_CARD_2], my key [SECRET_3] ::[EMAIL_4]"), "ok");

        assertThat(recordedQuestion()).startsWith("I am [EMAIL_1], my card is [CREDIT_CARD_2], my key [SECRET_3] ").endsWith("[EMAIL_4]");
    }

    @Test
    void aSecretInBracketsIsNotTakenForAPlaceholder() {
        recordAndReplay(Redaction.defaults().secrets("HUNTER_2", "ZEBRA_CROSSING_123456"), ask("[HUNTER_2] [ZEBRA_CROSSING_123456]"), "ok");

        assertThat(recordedQuestion()).isEqualTo("[[SECRET_1]] [[SECRET_2]]");
    }

    @RepeatedTest(300)
    void aRecordingIsFoundWhateverTheSecretsAre(RepetitionInfo repetition) {
        Random random = new Random(repetition.getCurrentRepetition());
        List<String> words = List.of("SECRET", "secret", "_1]", "[", "]", "_", "EMAIL", "CREDIT_CARD", "IP_ADDRESS", "PHONE", "REDACTED", "1", "2", "::", " ", "card", "bob",
                "@example.com", "customer", "order", "\"", ",", ":", "\\", "{", "}", "4111 1111 1111 1111", "bob@example.com", "[EMAIL_1]", "[SECRET_2]", "Basic ", "%20");
        List<String> secrets = Stream.generate(() -> some(random, words, 3)).filter(secret -> secret.strip().length() >= 6).limit(3).toList();
        String question = Stream.generate(() -> random.nextInt(4) == 0 ? secrets.get(random.nextInt(3)) : some(random, words, 2)).limit(12).collect(Collectors.joining(" "));

        recordAndReplay(Redaction.defaults().secrets(secrets.toArray(String[]::new)), ask(question), question);
    }

    private static String some(Random random, List<String> words, int most) {
        return IntStream.rangeClosed(0, random.nextInt(most)).mapToObj(at -> words.get(random.nextInt(words.size()))).collect(Collectors.joining());
    }

    @Test
    void aFieldLeftOutOnlyOnReplayDoesNotTakePartInTheMatching() {
        try (CassetteSession recording = session(CassetteMode.RECORD, Redaction.defaults())) {
            recording.chat("p", ask("model-1", "hi"), () -> answer("ok"));
        }

        assertThat(textOf(session(CassetteMode.REPLAY, Redaction.defaults().excludeFields("request.model")).chat("p", ask("model-2", "hi"), () -> answer("never"))))
                .isEqualTo("ok");
    }

    private String maskedJson(String secret, String json) {
        String given = recordAndReplay(Redaction.defaults().secrets(secret), ask(json), json);
        assertThat(recordedQuestion()).isEqualTo(given);
        return given;
    }

    @Test
    void insideJsonOnlyTheTextOfStringsIsMasked() {
        assertThat(maskedJson("998877", "{\"orderId\":998877,\"note\":\"pin 998877\",\"ok\":true,\"none\":null,\"list\":[998877,\"998877\"]}"))
                .isEqualTo("{\"orderId\":998877,\"note\":\"pin [SECRET_1]\",\"ok\":true,\"none\":null,\"list\":[998877,\"[SECRET_1]\"]}");
        assertThat(maskedJson("walrus\",", "{\"a\":\"x walrus\\\", y\",\"b\":\"walrus\",\"c\":1}")).isEqualTo("{\"a\":\"x [SECRET_1] y\",\"b\":\"walrus\",\"c\":1}");
        assertThat(maskedJson("walrus", "{\"to\":\"\\nbob@example.com\\u0020walrus\"}")).isEqualTo("{\"to\":\"\\n[EMAIL_1]\\u0020[SECRET_1]\"}");
        assertThat(maskedJson("998877", "{\"body\":\"{\\\"orderId\\\":998877,\\\"note\\\":\\\"998877\\\"}\"}"))
                .isEqualTo("{\"body\":\"{\\\"orderId\\\":998877,\\\"note\\\":\\\"[SECRET_1]\\\"}\"}");
        assertThat(maskedJson("wal\\rus", "[\"wal\\\\rus\",\"wal\\rus\"]")).isEqualTo("[\"[SECRET_1]\",\"[SECRET_1]\"]");
    }

    @Test
    void aTextThatIsNotJsonIsMaskedAsText() {
        assertThat(maskedJson("998877", "998877")).isEqualTo("[SECRET_1]");
        assertThat(maskedJson("998877", "{\"orderId\":998877")).isEqualTo("{\"orderId\":[SECRET_1]");
    }

    @Test
    void aPatternThatReachesOverSeveralValuesMasksTheStringsInIt() {
        recordAndReplay(Redaction.defaults().pattern("CUSTOMER", Pattern.compile("\"customer\":\"[^\"]*\"")), ask("{\"customer\":\"Ann\",\"id\":1}"), "ok");

        assertThat(recordedQuestion()).isEqualTo("{\"customer\":\"[CUSTOMER_1]\",\"id\":1}");
    }

    @Test
    void aToolCallWithTheNumberOfAShortSecretStillRuns() {
        ToolCall call = new ToolCall("call_1", "function", "cancelOrder", "{\"orderId\":998877,\"why\":\"998877 said so\"}");
        try (CassetteSession recording = session(CassetteMode.RECORD, Redaction.defaults().secrets("998877"))) {
            recording.chat("p", new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi"),
                    new ChatMessage("assistant", "", List.of(call), null), new ChatMessage("tool", "ok", List.of(), "call_1")), false), () -> answer("ok"));
            List<StreamChunk> given = read(recording.stream("p", Recorded.askStreaming("hi"), () -> liveStream(Stream.concat(
                    Stream.of("{\"orderId\":99", "8877,\"why\":\"99", "8877 said so\"}").map(piece ->
                            new StreamChunk("c", 0, null, false, List.of(new ToolCallDelta(0, "call_1", "cancelOrder", piece)), null)),
                    Stream.of(new StreamChunk("c", 3, "", true))).toList(), null)));
            assertThat(given.stream().flatMap(chunk -> chunk.toolCallDeltas().stream()).map(ToolCallDelta::argumentsFragment).collect(Collectors.joining()))
                    .isEqualTo("{\"orderId\":998877,\"why\":\"[SECRET_1] said so\"}");
        }

        assertThat(store.read("trip").orElseThrow()).contains("{\\\"orderId\\\":998877,\\\"why\\\":\\\"[SECRET_1] said so\\\"}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"id\":998877665544}", "{\"a\":{\"id\":[1,998877665544.0]}}", "{\"n\":\"{\\\"id\\\":998877665544}\"}"})
    void aLongSecretThatIsANumberRefusesTheFile(String json) {
        CassetteSession recording = session(CassetteMode.RECORD, Redaction.defaults().withoutPii().secrets("998877665544"));
        recording.chat("p", ask(json), () -> answer("ok"));

        assertThatThrownBy(recording::close).isInstanceOf(CassetteSecretException.class).message().doesNotContain("998877665544");
        assertThat(store.read("trip")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"walrus\",\"parade", "alrus\",", "walrus-parade\",\"of-the-zebras"})
    void aSecretThatReachesFromOneValueIntoTheNextRefusesTheFile(String secret) {
        CassetteSession recording = session(CassetteMode.RECORD, Redaction.defaults().secrets(secret));
        recording.chat("p", ask("[\"walrus\",\"parade\",\"walrus-parade\",\"of-the-zebras\"]"), () -> answer("ok"));

        assertThatThrownBy(recording::close).isInstanceOf(CassetteSecretException.class);
    }

    @Test
    void jsonThatMaskingWouldBreakIsNotRecorded() {
        CassetteSession recording = session(CassetteMode.RECORD, Redaction.defaults().secrets("walrus-parade"));

        assertThatThrownBy(() -> recording.chat("p", ask("{\"walrus-parade\":1,\"WALRUS-PARADE\":2}"), () -> answer("ok")))
                .isInstanceOf(CassetteSecretException.class).hasMessageContaining("request.messages[0].content").message().doesNotContainIgnoringCase("walrus");
        assertThatThrownBy(recording::close).isInstanceOf(CassetteSecretException.class).hasMessageContaining("was not written");
        assertThat(store.read("trip")).isEmpty();
    }

    private static Object someJson(Random random, List<String> pieces, int depth) {
        return switch (random.nextInt(depth > 3 ? 4 : 7)) {
            case 0 -> Json.Num.of(random.nextInt(3) == 0 ? 998877 : random.nextInt(1000));
            case 1 -> random.nextBoolean();
            case 2, 3 -> some(random, pieces, 5);
            case 4 -> Json.compact(someJson(random, pieces, depth + 1));
            case 5 -> IntStream.range(0, random.nextInt(4)).mapToObj(at -> someJson(random, pieces, depth + 1)).toList();
            default -> {
                Map<String, Object> members = new LinkedHashMap<>();
                IntStream.range(0, random.nextInt(4)).forEach(at -> members.put(at + some(random, pieces, 2), someJson(random, pieces, depth + 1)));
                yield members;
            }
        };
    }

    /** The structure, numbers and literals; the strings and names only where they are. */
    private static Object shapeOf(Object json) {
        return switch (json) {
            case Map<?, ?> map -> map.values().stream().map(CassetteMaskingRoundTripTest::shapeOf).toList();
            case List<?> list -> list.stream().map(CassetteMaskingRoundTripTest::shapeOf).toList();
            case String text -> "text";
            case null -> "null";
            default -> json;
        };
    }

    private static List<String> stringsIn(Object json) {
        return switch (json) {
            case Map<?, ?> map -> map.values().stream().flatMap(value -> stringsIn(value).stream()).toList();
            case List<?> list -> list.stream().flatMap(value -> stringsIn(value).stream()).toList();
            case String text -> parsed(text).map(CassetteMaskingRoundTripTest::stringsIn).orElse(List.of(text));
            case null, default -> List.of();
        };
    }

    private static Optional<Object> parsed(String text) {
        try {
            return Optional.of(Json.parse(text)).filter(value -> Json.isContainer(value) || value instanceof String);
        } catch (Json.SyntaxException notJson) {
            return Optional.empty();
        }
    }

    @RepeatedTest(400)
    void whatWasJsonIsJsonOfTheSameShapeOrNothingIsWritten(RepetitionInfo repetition) {
        Random random = new Random(repetition.getCurrentRepetition());
        List<String> signs = List.of("\"", ",", "\\", "998877", "walrus", ":", "}", "]", "{", "é", "\n", "/", "a", "0", "[SECRET_1]", "😀");
        List<String> secrets = Stream.generate(() -> some(random, signs, 5)).filter(secret -> secret.length() >= 6 && !secret.isBlank()).limit(2).toList();
        List<String> pieces = new ArrayList<>(signs);
        pieces.addAll(secrets);
        pieces.add("bob@example.com");
        List<Object> value = List.of(someJson(random, pieces, 0), someJson(random, pieces, 0), secrets.getFirst());
        String json = random.nextBoolean() ? Json.compact(value) : Json.pretty(value);
        Redaction redaction = Redaction.defaults().secrets(secrets.toArray(String[]::new));
        CassetteSession recording = session(CassetteMode.RECORD, redaction);
        String given;
        try {
            given = textOf(recording.chat("p", ask(json), () -> answer(json)));
            recording.close();
        } catch (CassetteSecretException refused) {
            assertThat(store.read("trip")).isEmpty();
            return;
        }

        assertThat(given).isEqualTo(recordedQuestion());
        assertThat(shapeOf(Json.parse(given))).isEqualTo(shapeOf(value));
        assertThat(stringsIn(Json.parse(given))).allSatisfy(text -> assertThat(withoutPlaceholders(text)).doesNotContain(secrets));
        assertThat(textOf(session(CassetteMode.REPLAY, redaction).chat("p", ask(json), () -> answer("never")))).isEqualTo(given);
    }

    private static String withoutPlaceholders(String text) {
        return text.replaceAll("\\[[A-Z_]+_\\d+]", "\u0000");
    }
}
