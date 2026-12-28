package com.aether.gateway.testkit.cassette;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A cassette is read from a file someone else may have written or
 * edited, by a JSON reader this module owns. These tests hold that
 * reader and its writer to the JSON grammar: what they accept, what they
 * refuse and how they say so, and that whatever is written reads back
 * to the same bytes.
 */
class CassetteJsonConformanceTest {

    private static final String POSITION = ".* at line \\d+, column \\d+\\.";

    private static String cassette(String interactions) {
        return "{\"version\": 1, \"format\": \"aether-cassette\", \"interactions\": " + interactions + "}";
    }

    private static void assertRefused(String document, String message) {
        assertThatThrownBy(() -> Cassette.parse(document))
                .as(document)
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage(message);
    }

    private static String content(String jsonString) {
        String document = cassette("[{\"provider\": \"p\", \"operation\": \"chat\", \"request\": {\"model\": \"m\", \"messages\": ["
                + "{\"role\": \"user\", \"content\": " + jsonString + "}]}, \"error\": {\"code\": \"c\", \"message\": \"m\", \"status\": 500, "
                + "\"retryable\": false}}]");
        return ((RecordedInteraction.Chat) Cassette.parse(document).interactions().get(0)).request().messages().get(0).content();
    }

    @Test
    void everyEscapeIsRead() {
        assertThat(content("\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u0041 \\u00e9 \\u00E9 \\ud83d\\ude00 \\u0000\""))
                .isEqualTo("\" \\ / \b \f \n \r \t A \u00e9 \u00e9 \ud83d\ude00 \u0000");
    }

    @Test
    void everyCharacterIsWrittenSoThatItReadsBackAndTheFileIsValidUtf8() {
        IntStream.rangeClosed(0, 0xFFFF).forEach(unit -> {
            String text = "a" + (char) unit + "b";
            String written = Json.quote(text);

            assertThat(Json.parse(written)).as("U+%04X", unit).isEqualTo(text);
            assertThat(new String(written.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).as("U+%04X as UTF-8", unit).isEqualTo(written);
        });
    }

    @Test
    void controlCharactersAndLoneSurrogatesAreWrittenAsEscapesAndPairsAsTheyAre() {
        assertThat(Json.quote("\u0000\u0001\u001f")).isEqualTo("\"\\u0000\\u0001\\u001f\"");
        assertThat(Json.quote("\b\f\n\r\t\"\\/")).isEqualTo("\"\\b\\f\\n\\r\\t\\\"\\\\/\"");
        assertThat(Json.quote("half \ud83d")).isEqualTo("\"half \\ud83d\"");
        assertThat(Json.quote("\ude00 half")).isEqualTo("\"\\ude00 half\"");
        assertThat(Json.quote("\ude00\ud83d")).isEqualTo("\"\\ude00\\ud83d\"");
        assertThat(Json.quote("whole \ud83d\ude00 caf\u00e9 \u4e2d")).isEqualTo("\"whole \ud83d\ude00 caf\u00e9 \u4e2d\"");
    }

    @Test
    void anEmojiAProviderSplitAcrossTwoChunksSurvivesTheFile() {
        RecordedInteraction.Stream split = new RecordedInteraction.Stream("primary", Recorded.askStreaming("Smile"),
                List.of(new com.aether.gateway.core.domain.ProviderResponse.StreamChunk("c1", 0, "smile \ud83d", false),
                        new com.aether.gateway.core.domain.ProviderResponse.StreamChunk("c1", 1, "\ude00", true)),
                new StreamEnd.Completed(), List.of());

        String file = Cassette.of(List.of(split)).toJson();

        assertThat(new String(file.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).isEqualTo(file);
        assertThat(Cassette.parse(file).interactions()).containsExactly(split);
    }

    @Test
    void aStringMustEscapeControlCharactersAndUseKnownEscapes() {
        assertRefused(cassette("[\"line\nbreak\"]"),
                "Not valid JSON: control character U+000A in a string must be written as an escape at line 1, column 67.");
        assertRefused(cassette("[\"tab\there\"]"),
                "Not valid JSON: control character U+0009 in a string must be written as an escape at line 1, column 66.");
        assertRefused(cassette("[\"\\x41\"]"), "Not valid JSON: unknown escape \\x at line 1, column 63.");
        assertRefused(cassette("[\"\\u12\"]"), "Not valid JSON: \\u must be followed by four hexadecimal digits at line 1, column 63.");
        assertRefused(cassette("[\"\\u12G4\"]"), "Not valid JSON: \\u must be followed by four hexadecimal digits at line 1, column 63.");
        assertRefused(cassette("[\"\\u+123\"]"), "Not valid JSON: \\u must be followed by four hexadecimal digits at line 1, column 63.");
        assertRefused(cassette("[\"open]"), "Not valid JSON: a string is not closed at line 1, column 62.");
        assertRefused("{\"a\": \"open\\", "Not valid JSON: a string is not closed at line 1, column 7.");
        assertRefused("{\"a\": \"open\\\"", "Not valid JSON: a string is not closed at line 1, column 7.");
    }

    @Test
    void numbersAreWrittenBackExactlyAsTheyWereRead() {
        List<String> numbers = List.of("0", "-0", "1", "-1", "42", "9007199254740993", "-9223372036854775808", "123456789012345678901234567890",
                "0.1", "-0.000001", "3.141592653589793", "1.0", "1.10", "1e10", "1E10", "1e+10", "1E-7", "1.5e+300", "1.7976931348623157E308",
                "4.9E-324", "0e0", "0.0e-0", "1e9999", "-1.234567890123456789012345678901234567890e-4321");

        String written = Json.pretty(Json.parse("[" + String.join(",", numbers) + "]"));

        assertThat(written).isEqualTo("[" + String.join(", ", numbers) + "]");
    }

    @Test
    void everyDoubleLongAndFloatIsReadBackAsTheSameValue() {
        Random random = new Random(175);
        List<Double> doubles = new ArrayList<>(List.of(0.0, -0.0, 1.0, 0.1, 0.2 + 0.1, Double.MAX_VALUE, Double.MIN_VALUE, -Double.MIN_NORMAL, 1e21, 1e-7));
        IntStream.range(0, 2_000).forEach(index -> doubles.add(Double.longBitsToDouble(random.nextLong())));
        doubles.stream().filter(Double::isFinite).forEach(value ->
                assertThat(((Json.Num) Json.parse(Json.pretty(Json.Num.of(value)))).doubleValue()).isEqualTo(value));

        IntStream.range(0, 2_000).mapToObj(index -> Float.intBitsToFloat(random.nextInt())).filter(Float::isFinite).forEach(value ->
                assertThat(((Json.Num) Json.parse(Json.pretty(Json.Num.of(value)))).floatValue()).isEqualTo(value));

        List.of(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, random.nextLong()).forEach(value ->
                assertThat(((Json.Num) Json.parse(Json.pretty(Json.Num.of(value)))).decimal().longValueExact()).isEqualTo(value));
    }

    @Test
    void aNumberJsonCannotExpressIsNotWritten() {
        assertThatThrownBy(() -> Json.Num.of(Double.NaN)).isInstanceOf(IllegalArgumentException.class).hasMessage("JSON has no number for NaN");
        assertThatThrownBy(() -> Json.Num.of(Double.NEGATIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("JSON has no number for -Infinity");
        assertThatThrownBy(() -> Json.Num.of(Float.POSITIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("JSON has no number for Infinity");
    }

    @Test
    void aMalformedNumberIsRefused() {
        List.of("01", "-01", "1.", ".5", "+1", "-", "1e", "1e+", "1.e5", "0x10", "1_000", "1,5e", "--1", "1e1.5").forEach(number ->
                assertThatThrownBy(() -> Cassette.parse(cassette("[" + number + "]")))
                        .as(number)
                        .isInstanceOf(CassetteFormatException.class)
                        .hasMessageMatching("Not valid JSON: " + POSITION));
        assertRefused(cassette("[01]"), "Not valid JSON: bad number 01 at line 1, column 62.");
        assertRefused(cassette("[NaN]"), "Not valid JSON: unexpected character 'N' at line 1, column 62.");
        assertRefused(cassette("[-Infinity]"), "Not valid JSON: bad number - at line 1, column 62.");
        assertRefused(cassette("[1e10000]"), "Not valid JSON: number 1e10000 has an exponent of more than four digits at line 1, column 62.");
    }

    @Test
    void aHugeVersionNumberIsRefusedWithoutBeingExpanded() {
        assertRefused("{\"version\": 1e9999, \"format\": \"aether-cassette\", \"interactions\": []}",
                "Cassette format version 1e9999 is newer than this aether-testkit reads (version 2). "
                        + "Upgrade aether-testkit, or record the cassette again.");
        assertRefused("{\"version\": 1.5, \"format\": \"aether-cassette\", \"interactions\": []}",
                "Not an Aether cassette: \"version\" must be a whole number, but is 1.5.");
    }

    @Test
    void nestingIsLimitedAndTooDeepADocumentFailsCleanly() {
        String deepest = "[".repeat(199) + "]".repeat(199);
        assertThatCode(() -> Json.parse(cassette(deepest))).doesNotThrowAnyException();

        assertRefused(cassette("[".repeat(200) + "]".repeat(200)),
                "Not valid JSON: nested more than 200 levels deep at line 1, column 260.");
        assertThatThrownBy(() -> Cassette.parse("[".repeat(1_000_000)))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Not valid JSON: nested more than 200 levels deep at line 1, column 201.");
        assertThatThrownBy(() -> Cassette.parse("{\"a\":".repeat(1_000_000)))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Not valid JSON: nested more than 200 levels deep at line 1, column 1001.");
    }

    @Test
    void aToolDefinitionNestedTooDeepToEmbedIsKeptAsTextAndTheCassetteStillReads() {
        String deepSchema = "{\"a\":".repeat(250) + "1" + "}".repeat(250);
        RecordedInteraction.Chat chat = Recorded.chat("primary",
                new com.aether.gateway.core.domain.ChatCompletionRequest("gpt-4o", Recorded.ask("Hi").messages(), false, null, List.of(deepSchema)),
                Recorded.answer("Hello"));

        String file = Cassette.of(List.of(chat)).toJson();

        assertThat(Cassette.parse(file).toJson()).isEqualTo(file);
    }

    @Test
    void aFieldMayAppearOnlyOnce() {
        assertRefused("{\"version\": 1, \"format\": \"aether-cassette\", \"version\": 1, \"interactions\": []}",
                "Not valid JSON: field \"version\" appears twice at line 1, column 45.");
        assertRefused("{\"version\": 1,\n \"format\": \"aether-cassette\",\n \"interactions\": [],\n \"f\\u006frmat\": \"x\"}",
                "Not valid JSON: field \"format\" appears twice at line 4, column 2.");
    }

    @Test
    void nothingMayFollowTheDocument() {
        assertRefused(cassette("[]") + " x", "Not valid JSON: unexpected content after the document at line 1, column 65.");
        assertRefused(cassette("[]") + cassette("[]"), "Not valid JSON: unexpected content after the document at line 1, column 64.");
        assertRefused(cassette("[]") + "\n,", "Not valid JSON: unexpected content after the document at line 2, column 1.");
        assertThatCode(() -> Cassette.parse(" \t\r\n" + cassette("[]") + " \r\n\t ")).doesNotThrowAnyException();
    }

    @Test
    void whatIsNotJsonIsRefused() {
        Map<String, String> refused = new LinkedHashMap<>();
        refused.put("", "Not valid JSON: unexpected end of the document at line 1, column 1.");
        refused.put("   \n ", "Not valid JSON: unexpected end of the document at line 2, column 2.");
        refused.put("\ufeff{}", "Not valid JSON: unexpected character U+FEFF (a byte order mark; save the file without one) at line 1, column 1.");
        refused.put("{'version': 1}", "Not valid JSON: expected a field name at line 1, column 2.");
        refused.put("{version: 1}", "Not valid JSON: expected a field name at line 1, column 2.");
        refused.put("{\"version\" 1}", "Not valid JSON: expected ':' at line 1, column 12.");
        refused.put("{\"version\": 1,}", "Not valid JSON: expected a field name at line 1, column 15.");
        refused.put("{\"a\": [1, 2,]}", "Not valid JSON: unexpected character ']' at line 1, column 13.");
        refused.put("{\"a\": [1 2]}", "Not valid JSON: expected ']' at line 1, column 10.");
        refused.put("{\"a\": True}", "Not valid JSON: unexpected character 'T' at line 1, column 7.");
        refused.put("{\"a\": tru}", "Not valid JSON: unexpected character 't' at line 1, column 7.");
        refused.put("{\"a\": nul", "Not valid JSON: unexpected character 'n' at line 1, column 7.");
        refused.put("{\"a\": 1} // note", "Not valid JSON: unexpected content after the document at line 1, column 10.");
        refused.put("/* note */ {}", "Not valid JSON: unexpected character '/' at line 1, column 1.");
        refused.put("{\"a\": 1\n\n  \"b\": 2}", "Not valid JSON: expected '}' at line 3, column 3.");
        refused.put("{\"a\": \u0001}", "Not valid JSON: unexpected character U+0001 at line 1, column 7.");
        refused.forEach(CassetteJsonConformanceTest::assertRefused);
    }

    @Test
    void everyTruncationOfACassetteIsRefusedWithItsPosition() {
        String whole = Recorded.resource(Recorded.SAMPLE).stripTrailing();

        IntStream.range(0, whole.length()).forEach(length ->
                assertThatThrownBy(() -> Cassette.parse(whole.substring(0, length)))
                        .as("the first %d characters", length)
                        .isInstanceOf(CassetteFormatException.class)
                        .hasMessageMatching("Not valid JSON: " + POSITION));
    }

    @Test
    void aValueOfTheWrongTypeOrShapeIsRefusedWithItsPosition() {
        String document = """
                {
                  "version": 1,
                  "format": "aether-cassette",
                  "interactions": [
                    {
                      "provider": "primary",
                      "operation": "chat",
                      "request": {
                        "model": "gpt-4o",
                        "messages": [
                          { "role": "user", "content": "Hi" }
                        ],
                        "maxTokens": 64
                      },
                      "error": { "code": "provider_error", "message": "down", "status": 503, "retryable": true }
                    }
                  ]
                }
                """;
        assertThatCode(() -> Cassette.parse(document)).doesNotThrowAnyException();

        assertRefused(document.replace("\"model\": \"gpt-4o\"", "\"model\": 4"),
                "Field \"model\" at interactions[0].request (line 9, column 9) must be a string.");
        assertRefused(document.replace("[\n          { \"role\": \"user\", \"content\": \"Hi\" }\n        ]", "\"Hi\""),
                "Field \"messages\" at interactions[0].request (line 10, column 9) must be an array.");
        assertRefused(document.replace("{ \"role\": \"user\", \"content\": \"Hi\" }", "\"Hi\""),
                "Expected an object at interactions[0].request.messages[0] (line 11, column 11), but found \"Hi\".");
        assertRefused(document.replace("\"content\": \"Hi\"", "\"content\": null"),
                "Missing field \"content\" at interactions[0].request.messages[0] (line 11, column 11).");
        assertRefused(document.replace("\"content\": \"Hi\"", "\"content\": \"Hi\", \"name\": \"x\""),
                "Unknown field \"name\" at interactions[0].request.messages[0] (line 11, column 46). "
                        + "Cassette format version 1 has no such field; a format that adds one carries a higher version.");
        assertRefused(document.replace("\"maxTokens\": 64", "\"maxTokens\": 64.5"),
                "Field \"maxTokens\" at interactions[0].request (line 13, column 9) must be a whole number.");
        assertRefused(document.replace("\"maxTokens\": 64", "\"maxTokens\": 4294967360"),
                "Field \"maxTokens\" at interactions[0].request (line 13, column 9) must be a whole number between -2147483648 and 2147483647.");
        assertRefused(document.replace("\"status\": 503", "\"status\": \"503\""),
                "Field \"status\" at interactions[0].error (line 15, column 63) must be a number.");
        assertRefused(document.replace("\"retryable\": true", "\"retryable\": \"yes\""),
                "Field \"retryable\" at interactions[0].error (line 15, column 78) must be true or false.");
        assertRefused(document.replace("\"operation\": \"chat\"", "\"operation\": \"fax\""),
                "Field \"operation\" at interactions[0] (line 7, column 7) must be one of chat, stream, embedding, but is \"fax\".");
        assertRefused(document.replace("\"interactions\": [", "\"interactions\": [ \"oops\","),
                "Expected an object at interactions[0] (line 4, column 21), but found \"oops\".");
        assertRefused(document.replace("\"interactions\": [", "\"interactions\": [ 7,"), "Expected an object at interactions[0], but found 7.");
        assertRefused(document.replace("\"version\": 1,", "\"version\": 1, \"recordedAt\": \"today\","),
                "Unknown field \"recordedAt\" at the top level (line 2, column 17). "
                        + "Cassette format version 1 has no such field; a format that adds one carries a higher version.");
        assertRefused("[]", "Not an Aether cassette: the file must hold a JSON object.");
    }

    @Test
    void noDamageToACassetteMakesTheReaderFailInAnyOtherWay() {
        String whole = Recorded.resource(Recorded.SAMPLE);
        String replacements = "{}[]\",:\\0123456789.-+eEtfnu \n\u0000\ud83dxyz";
        Random random = new Random(175);

        IntStream.range(0, 20_000).forEach(round -> {
            StringBuilder damaged = new StringBuilder(whole);
            IntStream.rangeClosed(0, random.nextInt(3)).forEach(change -> {
                int at = random.nextInt(damaged.length());
                switch (random.nextInt(3)) {
                    case 0 -> damaged.deleteCharAt(at);
                    case 1 -> damaged.insert(at, replacements.charAt(random.nextInt(replacements.length())));
                    default -> damaged.setCharAt(at, replacements.charAt(random.nextInt(replacements.length())));
                }
            });
            try {
                Cassette.parse(damaged.toString());
            } catch (CassetteFormatException refused) {
                assertThat(refused.getMessage()).isNotBlank();
            } catch (Throwable other) {
                throw new AssertionError("Round " + round + " failed with " + other + " for:\n" + damaged, other);
            }
        });
    }

    @Test
    void anyDocumentIsWrittenReadAndWrittenAgainToTheSameBytes() {
        Random random = new Random(175);

        IntStream.range(0, 500).forEach(round -> {
            Object document = randomValue(random, 0);

            String pretty = Json.pretty(document);
            String compact = Json.compact(document);

            assertThat(Json.parse(pretty)).as("round %d", round).isEqualTo(document);
            assertThat(Json.pretty(Json.parse(pretty))).as("round %d, pretty", round).isEqualTo(pretty);
            assertThat(Json.compact(Json.parse(compact))).as("round %d, compact", round).isEqualTo(compact);
            assertThat(Json.pretty(Json.parse(compact))).as("round %d, compact to pretty", round).isEqualTo(pretty);
            assertThat(new String(pretty.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).as("round %d, UTF-8", round).isEqualTo(pretty);
        });
    }

    private static Object randomValue(Random random, int depth) {
        int kind = random.nextInt(depth > 5 ? 6 : 10);
        return switch (kind) {
            case 0 -> null;
            case 1 -> random.nextBoolean();
            case 2 -> randomText(random);
            case 3 -> Json.Num.of(random.nextLong());
            case 4 -> Json.Num.of(Double.longBitsToDouble(random.nextLong() & 0x7FEFFFFFFFFFFFFFL) * (random.nextBoolean() ? 1 : -1));
            case 5 -> Json.parse(randomNumberText(random));
            case 6, 7 -> IntStream.range(0, random.nextInt(5))
                    .mapToObj(index -> randomValue(random, depth + 1))
                    .collect(Collectors.toCollection(ArrayList::new));
            default -> {
                Map<String, Object> members = new LinkedHashMap<>();
                IntStream.range(0, random.nextInt(5)).forEach(index -> members.put(randomText(random), randomValue(random, depth + 1)));
                yield members;
            }
        };
    }

    private static String randomText(Random random) {
        String interesting = "\"\\/\b\f\n\r\t\u0000\u001f\u007f\u0080\u00e9\u2028\ud83d\ude00\ufeff\uffff {}[]:,";
        return IntStream.range(0, random.nextInt(12))
                .mapToObj(index -> String.valueOf(random.nextInt(3) == 0
                        ? interesting.charAt(random.nextInt(interesting.length()))
                        : (char) random.nextInt(0x10000)))
                .collect(Collectors.joining());
    }

    private static String randomNumberText(Random random) {
        String whole = random.nextInt(4) == 0 ? "0" : (1 + random.nextInt(9)) + digits(random, random.nextInt(25));
        String fraction = random.nextBoolean() ? "" : "." + digits(random, 1 + random.nextInt(20));
        String exponent = random.nextBoolean() ? "" : (random.nextBoolean() ? "e" : "E") + List.of("", "+", "-").get(random.nextInt(3))
                + digits(random, 1 + random.nextInt(4));
        return (random.nextBoolean() ? "-" : "") + whole + fraction + exponent;
    }

    private static String digits(Random random, int count) {
        return IntStream.range(0, count).mapToObj(index -> String.valueOf(random.nextInt(10))).collect(Collectors.joining());
    }
}
