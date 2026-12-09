package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayloadLimitsTest {

    private static ChatMessage user(String text) {
        return new ChatMessage("user", text);
    }

    private static ChatMessage toolResult(String id, String body) {
        return new ChatMessage("tool", body, List.of(), id);
    }

    private static ChatCompletionRequest request(ChatMessage... messages) {
        return new ChatCompletionRequest("gpt-4o", List.of(messages), false);
    }

    private static PayloadLimits reject(Integer maxToolResultBytes, Integer maxMessages) {
        return new PayloadLimits(maxToolResultBytes, maxMessages, PayloadLimits.OverLimitAction.REJECT, 0);
    }

    private static PayloadLimits trimOlderThan(int keepTurns, Integer maxToolResultBytes) {
        return new PayloadLimits(maxToolResultBytes, null, PayloadLimits.OverLimitAction.TRIM, keepTurns);
    }

    @Test
    void noLimitsLeaveTheRequestUntouched() {
        ChatCompletionRequest original = request(user("hi"), toolResult("c1", "x".repeat(10_000)));

        assertThat(PayloadLimits.NONE.apply(original)).isEqualTo(new PayloadOutcome.Within(original, 0));
    }

    @Test
    void aToolResultOverTheLimitIsRejectedInRejectMode() {
        PayloadOutcome outcome = reject(100, null).apply(request(user("hi"), toolResult("c1", "x".repeat(101))));

        assertThat(outcome).isInstanceOfSatisfying(PayloadOutcome.Exceeded.class, exceeded -> {
            assertThat(exceeded.errorCode()).isEqualTo("tool_result_too_large");
            assertThat(exceeded.message()).contains("101").contains("100");
        });
    }

    @Test
    void aToolResultExactlyAtTheLimitIsAllowed() {
        ChatCompletionRequest original = request(user("hi"), toolResult("c1", "x".repeat(100)));

        assertThat(reject(100, null).apply(original)).isEqualTo(new PayloadOutcome.Within(original, 0));
    }

    @Test
    void toolResultSizeIsMeasuredInUtf8Bytes() {
        PayloadOutcome outcome = reject(3, null).apply(request(user("hi"), toolResult("c1", "éé")));

        assertThat(outcome).isInstanceOf(PayloadOutcome.Exceeded.class);
    }

    @Test
    void moreMessagesThanTheKeyAllowsAreRejected() {
        PayloadOutcome outcome = reject(null, 2).apply(request(user("a"), user("b"), user("c")));

        assertThat(outcome).isInstanceOfSatisfying(PayloadOutcome.Exceeded.class,
                exceeded -> assertThat(exceeded.errorCode()).isEqualTo("too_many_messages"));
    }

    @Test
    void tooManyMessagesIsRejectedEvenInTrimMode() {
        PayloadLimits limits = new PayloadLimits(null, 2, PayloadLimits.OverLimitAction.TRIM, 1);

        assertThat(limits.apply(request(user("a"), user("b"), user("c")))).isInstanceOf(PayloadOutcome.Exceeded.class);
    }

    @Test
    void trimModeReplacesToolResultsOlderThanTheKeptTurns() {
        String oldBody = "o".repeat(500);
        ChatCompletionRequest original = request(
                user("turn 1"), toolResult("c1", oldBody),
                user("turn 2"), toolResult("c2", "recent"));

        PayloadOutcome outcome = trimOlderThan(1, null).apply(original);

        assertThat(outcome).isInstanceOfSatisfying(PayloadOutcome.Within.class, within -> {
            List<ChatMessage> messages = within.request().messages();
            assertThat(messages.get(1).content()).isEqualTo(PayloadLimits.placeholderFor(500));
            assertThat(messages.get(1).toolCallId()).isEqualTo("c1");
            assertThat(messages.get(3).content()).isEqualTo("recent");
            assertThat(messages.get(0).content()).isEqualTo("turn 1");
            assertThat(within.trimmedBytes()).isEqualTo(500 - PayloadLimits.placeholderFor(500).length());
        });
    }

    @Test
    void trimModeKeepsEverythingWhenTheConversationIsShorterThanTheKeptTurns() {
        ChatCompletionRequest original = request(user("turn 1"), toolResult("c1", "o".repeat(500)));

        assertThat(trimOlderThan(2, null).apply(original)).isEqualTo(new PayloadOutcome.Within(original, 0));
    }

    @Test
    void trimModeStillRejectsWhenARecentToolResultIsOverTheLimit() {
        ChatCompletionRequest original = request(
                user("turn 1"), toolResult("c1", "o".repeat(500)),
                user("turn 2"), toolResult("c2", "n".repeat(500)));

        assertThat(trimOlderThan(1, 100).apply(original)).isInstanceOf(PayloadOutcome.Exceeded.class);
    }

    @Test
    void trimModeSucceedsWhenOnlyOldToolResultsWereOverTheLimit() {
        ChatCompletionRequest original = request(
                user("turn 1"), toolResult("c1", "o".repeat(500)),
                user("turn 2"), toolResult("c2", "short"));

        assertThat(trimOlderThan(1, 100).apply(original)).isInstanceOfSatisfying(PayloadOutcome.Within.class,
                within -> assertThat(within.trimmedBytes()).isPositive());
    }

    @Test
    void trimmingPreservesTheRestOfTheRequest() {
        ChatCompletionRequest original = new ChatCompletionRequest("gpt-4o",
                List.of(user("t1"), toolResult("c1", "o".repeat(500)), user("t2")), true, 0.3, List.of("{}"), "auto");

        PayloadOutcome.Within within = (PayloadOutcome.Within) trimOlderThan(1, null).apply(original);

        assertThat(within.request().stream()).isTrue();
        assertThat(within.request().temperature()).isEqualTo(0.3);
        assertThat(within.request().tools()).containsExactly("{}");
        assertThat(within.request().toolChoice()).isEqualTo("auto");
    }

    @Test
    void aPlaceholderIsNeverLargerThanWhatItReplaces() {
        ChatCompletionRequest original = request(user("t1"), toolResult("c1", "ok"), user("t2"));

        assertThat(trimOlderThan(1, null).apply(original)).isEqualTo(new PayloadOutcome.Within(original, 0));
    }

    @Test
    void negativeLimitsAreRefused() {
        assertThatThrownBy(() -> new PayloadLimits(-1, null, PayloadLimits.OverLimitAction.REJECT, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PayloadLimits(null, null, PayloadLimits.OverLimitAction.TRIM, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLongConversationWithinTheKeyLimitPasses() {
        ChatMessage[] many = IntStream.range(0, 50).mapToObj(i -> user("m" + i)).toArray(ChatMessage[]::new);

        assertThat(reject(null, 50).apply(request(many))).isInstanceOf(PayloadOutcome.Within.class);
    }

    @Test
    void trimmingAToolResultKeepsEveryMessagesAttachments() {
        var image = Attachment.inline(Attachment.Kind.IMAGE, "image/png", "iVBORw0KGgo=");
        var withImage = user("look").withAttachments(java.util.List.of(image));
        var toolTurn = toolResult("c1", "x".repeat(500)).withAttachments(java.util.List.of(image));

        var outcome = (PayloadOutcome.Within) trimOlderThan(0, 100).apply(request(withImage, toolTurn));

        assertThat(outcome.request().messages()).allSatisfy(message -> assertThat(message.attachments()).containsExactly(image));
    }

    private static final String SCREENSHOT = "A".repeat(4000);

    private static ChatMessage screenshot(String text) {
        return user(text).withAttachments(List.of(Attachment.inline(Attachment.Kind.IMAGE, "image/png", SCREENSHOT)));
    }

    private static PayloadLimits images(PayloadLimits.OverLimitAction action, long maxImageBytes, int keepTurns) {
        return new PayloadLimits(null, null, action, keepTurns, maxImageBytes);
    }

    @Test
    void imageBytesOverTheLimitAreRejectedInRejectMode() {
        PayloadOutcome outcome = images(PayloadLimits.OverLimitAction.REJECT, 5000, 0)
                .apply(request(screenshot("one"), screenshot("two")));

        assertThat(outcome).isInstanceOfSatisfying(PayloadOutcome.Exceeded.class, exceeded -> {
            assertThat(exceeded.errorCode()).isEqualTo("images_too_large");
            assertThat(exceeded.message()).contains("6000").contains("5000");
        });
    }

    @Test
    void imageBytesExactlyAtTheLimitAreAllowed() {
        ChatCompletionRequest original = request(screenshot("one"), screenshot("two"));

        assertThat(images(PayloadLimits.OverLimitAction.REJECT, 6000, 0).apply(original)).isEqualTo(new PayloadOutcome.Within(original, 0));
    }

    @Test
    void imagesGivenByUrlAndDocumentsDoNotCountTowardsTheImageLimit() {
        ChatCompletionRequest original = request(
                user("a").withAttachments(List.of(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/a.png"))),
                user("b").withAttachments(List.of(Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", SCREENSHOT))));

        assertThat(images(PayloadLimits.OverLimitAction.REJECT, 10, 0).apply(original)).isEqualTo(new PayloadOutcome.Within(original, 0));
    }

    @Test
    void trimModeReplacesImagesOlderThanTheKeptTurnsWithAPlaceholder() {
        ChatCompletionRequest original = request(screenshot("turn 1"), screenshot("turn 2"));

        PayloadOutcome outcome = images(PayloadLimits.OverLimitAction.TRIM, 5000, 1).apply(original);

        assertThat(outcome).isInstanceOfSatisfying(PayloadOutcome.Within.class, within -> {
            List<ChatMessage> messages = within.request().messages();
            assertThat(messages.get(0).attachments()).isEmpty();
            assertThat(messages.get(0).content()).isEqualTo("turn 1\n" + PayloadLimits.imagePlaceholderFor(3000));
            assertThat(messages.get(1)).isEqualTo(original.messages().get(1));
            assertThat(within.trimmedBytes()).isEqualTo(3000 - ("\n" + PayloadLimits.imagePlaceholderFor(3000)).length());
        });
    }

    @Test
    void trimModeStillRejectsWhenRecentImagesAreOverTheLimit() {
        ChatCompletionRequest original = request(screenshot("turn 1"), screenshot("turn 2"));

        assertThat(images(PayloadLimits.OverLimitAction.TRIM, 2000, 1).apply(original)).isInstanceOfSatisfying(PayloadOutcome.Exceeded.class,
                exceeded -> assertThat(exceeded.errorCode()).isEqualTo("images_too_large"));
    }

    private static ChatCompletionRequest conversationOf(int size) {
        return request(IntStream.range(0, size).mapToObj(i -> user("m" + i)).toArray(ChatMessage[]::new));
    }

    @Test
    void withoutAPerKeyMessageLimitTheStandardCeilingOfOneHundredApplies() {
        assertThat(PayloadLimits.NONE.apply(conversationOf(100))).isInstanceOf(PayloadOutcome.Within.class);
        assertThat(PayloadLimits.NONE.apply(conversationOf(101))).isInstanceOfSatisfying(PayloadOutcome.Exceeded.class,
                exceeded -> assertThat(exceeded.errorCode()).isEqualTo("too_many_messages"));
    }

    @Test
    void aKeyMayRaiseItsMessageLimitAboveOneHundred() {
        assertThat(reject(null, 150).apply(conversationOf(120))).isInstanceOf(PayloadOutcome.Within.class);
    }

    @Test
    void theHardCeilingCapsAKeysRaisedMessageLimit() {
        assertThat(reject(null, 150).cappedAt(130).maxMessages()).isEqualTo(130);
        assertThat(reject(null, 50).cappedAt(130).maxMessages()).isEqualTo(50);
    }

    @Test
    void theHardCeilingAppliesToKeysWithoutAMessageLimit() {
        assertThat(PayloadLimits.NONE.cappedAt(1000).maxMessages()).isEqualTo(PayloadLimits.DEFAULT_MAX_MESSAGES);
        assertThat(PayloadLimits.NONE.cappedAt(40).maxMessages()).isEqualTo(40);
    }

    @Test
    void cappingKeepsEveryOtherLimit() {
        PayloadLimits limits = new PayloadLimits(10, 150, PayloadLimits.OverLimitAction.TRIM, 2, 99L);

        assertThat(limits.cappedAt(120)).isEqualTo(new PayloadLimits(10, 120, PayloadLimits.OverLimitAction.TRIM, 2, 99L));
    }

    @Test
    void negativeImageLimitIsRefused() {
        assertThatThrownBy(() -> new PayloadLimits(null, null, PayloadLimits.OverLimitAction.REJECT, 0, -1L))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
