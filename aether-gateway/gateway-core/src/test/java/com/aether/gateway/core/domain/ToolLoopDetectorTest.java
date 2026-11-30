package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ToolLoopDetectorTest {

    private static final UnaryOperator<String> AS_IS = json -> json;

    private static ChatMessage assistantCalling(String name, String argumentsJson) {
        return new ChatMessage("assistant", "", List.of(new ToolCall("call-" + name, "function", name, argumentsJson)), null);
    }

    private static List<ChatMessage> conversationRepeating(String name, String argumentsJson, int times) {
        return IntStream.range(0, times)
                .mapToObj(i -> assistantCalling(name, argumentsJson))
                .toList();
    }

    @Test
    void reportsALoopWhenTheSameCallRepeatsExactlyThresholdTimes() {
        var messages = conversationRepeating("search", "{\"q\":\"x\"}", 3);

        assertThat(ToolLoopDetector.detect(messages, AS_IS, 3))
                .map(ToolCallFingerprint::functionName)
                .contains("search");
    }

    @Test
    void doesNotReportALoopOneRepetitionBelowTheThreshold() {
        var messages = conversationRepeating("search", "{\"q\":\"x\"}", 2);

        assertThat(ToolLoopDetector.detect(messages, AS_IS, 3)).isEmpty();
    }

    @Test
    void callsWithDifferentArgumentsAreDistinct() {
        var messages = List.of(
                assistantCalling("search", "{\"q\":\"a\"}"),
                assistantCalling("search", "{\"q\":\"b\"}"),
                assistantCalling("search", "{\"q\":\"c\"}"));

        assertThat(ToolLoopDetector.detect(messages, AS_IS, 2)).isEmpty();
    }

    @Test
    void callsWithTheSameArgumentsButDifferentNamesAreDistinct() {
        var messages = List.of(
                assistantCalling("search", "{}"),
                assistantCalling("fetch", "{}"));

        assertThat(ToolLoopDetector.detect(messages, AS_IS, 2)).isEmpty();
    }

    @Test
    void argumentsAreComparedAfterCanonicalisation() {
        var messages = List.of(
                assistantCalling("search", "{\"a\":1,\"b\":2}"),
                assistantCalling("search", "{\"b\":2,\"a\":1}"));
        UnaryOperator<String> sortingCanonicaliser = json -> json.chars().sorted()
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();

        assertThat(ToolLoopDetector.detect(messages, sortingCanonicaliser, 2)).isPresent();
    }

    @Test
    void aThresholdOfZeroOrLessDisablesDetection() {
        var messages = conversationRepeating("search", "{}", 10);

        assertThat(ToolLoopDetector.detect(messages, AS_IS, 0)).isEmpty();
    }

    @Test
    void messagesWithoutToolCallsAreIgnored() {
        var messages = List.of(new ChatMessage("user", "hi"), new ChatMessage("user", "hi"));

        assertThat(ToolLoopDetector.detect(messages, AS_IS, 1)).isEmpty();
    }

    @Test
    void fingerprintsHashTheCanonicalArgumentsRatherThanStoringThem() {
        ToolCallFingerprint fingerprint = ToolCallFingerprint.of("search", "{\"q\":\"secret\"}");

        assertThat(fingerprint.argumentsHash()).hasSize(64).doesNotContain("secret");
        assertThat(fingerprint).isEqualTo(ToolCallFingerprint.of("search", "{\"q\":\"secret\"}"));
    }
}
