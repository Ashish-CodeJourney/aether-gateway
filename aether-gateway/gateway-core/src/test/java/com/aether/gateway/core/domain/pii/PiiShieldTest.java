package com.aether.gateway.core.domain.pii;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PiiShieldTest {

    private static ChatCompletionRequest chat(ChatMessage... messages) {
        return new ChatCompletionRequest("mock", List.of(messages), false, 0.2, List.of("{\"type\":\"function\"}"), "auto");
    }

    private static ChatCompletionRequest emailChat() {
        return chat(new ChatMessage("system", "Support desk."), new ChatMessage("user", "I am a@b.io"));
    }

    @Test
    void offPassesTheRequestThroughUntouchedWithoutScanning() {
        ChatCompletionRequest request = emailChat();

        PiiScreening<ChatCompletionRequest> screening = PiiShield.screen(request, PiiPolicy.OFF);

        assertThat(screening).isEqualTo(new PiiScreening.Passed<>(request, PiiVault.EMPTY, Map.of()));
    }

    @Test
    void anActiveModeWithNoCategoriesBehavesLikeOff() {
        ChatCompletionRequest request = emailChat();

        PiiScreening<ChatCompletionRequest> screening = PiiShield.screen(request, new PiiPolicy(PiiMode.REDACT, EnumSet.noneOf(PiiCategory.class)));

        assertThat(screening).isEqualTo(new PiiScreening.Passed<>(request, PiiVault.EMPTY, Map.of()));
    }

    @Test
    void redactReplacesPiiInEveryMessageAndKeepsTheVaultForRestoration() {
        PiiScreening<ChatCompletionRequest> screening = PiiShield.screen(emailChat(), PiiPolicy.of(PiiMode.REDACT));

        var passed = (PiiScreening.Passed<ChatCompletionRequest>) screening;
        assertThat(passed.request().messages()).extracting(ChatMessage::content).containsExactly("Support desk.", "I am [EMAIL_1]");
        assertThat(passed.vault().originals()).isEqualTo(Map.of("[EMAIL_1]", "a@b.io"));
        assertThat(passed.detections()).isEqualTo(Map.of(PiiCategory.EMAIL, 1L));
    }

    @Test
    void redactKeepsEveryOtherRequestFieldIntact() {
        ChatCompletionRequest original = emailChat();

        var passed = (PiiScreening.Passed<ChatCompletionRequest>) PiiShield.screen(original, PiiPolicy.of(PiiMode.REDACT));

        assertThat(passed.request().model()).isEqualTo(original.model());
        assertThat(passed.request().temperature()).isEqualTo(original.temperature());
        assertThat(passed.request().tools()).isEqualTo(original.tools());
        assertThat(passed.request().toolChoice()).isEqualTo(original.toolChoice());
        assertThat(passed.request().stream()).isEqualTo(original.stream());
        assertThat(passed.request().messages()).extracting(ChatMessage::role).containsExactly("system", "user");
    }

    @Test
    void redactCoversToolResultsAssistantHistoryAndToolCallArguments() {
        ChatCompletionRequest request = chat(
                new ChatMessage("assistant", "", List.of(new ToolCall("call_1", "function", "lookup", "{\"ip\":\"10.0.0.1\"}")), null),
                new ChatMessage("tool", "owner is a@b.io", List.of(), "call_1"),
                new ChatMessage("assistant", "So a@b.io owns it."));

        var passed = (PiiScreening.Passed<ChatCompletionRequest>) PiiShield.screen(request, PiiPolicy.of(PiiMode.REDACT));

        List<ChatMessage> messages = passed.request().messages();
        assertThat(messages.get(0).toolCalls().getFirst())
                .isEqualTo(new ToolCall("call_1", "function", "lookup", "{\"ip\":\"[IP_ADDRESS_1]\"}"));
        assertThat(messages.get(1).content()).isEqualTo("owner is [EMAIL_1]");
        assertThat(messages.get(1).toolCallId()).isEqualTo("call_1");
        assertThat(messages.get(2).content()).isEqualTo("So [EMAIL_1] owns it.");
    }

    @Test
    void maskRedactsButKeepsNoVaultSoNothingIsRestored() {
        var passed = (PiiScreening.Passed<ChatCompletionRequest>) PiiShield.screen(emailChat(), PiiPolicy.of(PiiMode.MASK));

        assertThat(passed.request().messages().get(1).content()).isEqualTo("I am [EMAIL_1]");
        assertThat(passed.vault()).isEqualTo(PiiVault.EMPTY);
        assertThat(passed.detections()).isEqualTo(Map.of(PiiCategory.EMAIL, 1L));
    }

    @Test
    void blockRejectsARequestContainingPii() {
        PiiScreening<ChatCompletionRequest> screening = PiiShield.screen(emailChat(), PiiPolicy.of(PiiMode.BLOCK));

        assertThat(screening).isEqualTo(new PiiScreening.Blocked<ChatCompletionRequest>(Map.of(PiiCategory.EMAIL, 1L)));
    }

    @Test
    void blockPassesACleanRequestThroughUnchanged() {
        ChatCompletionRequest clean = chat(new ChatMessage("user", "hello"));

        assertThat(PiiShield.screen(clean, PiiPolicy.of(PiiMode.BLOCK)))
                .isEqualTo(new PiiScreening.Passed<>(clean, PiiVault.EMPTY, Map.of()));
    }

    @Test
    void onlyTheEnabledCategoriesAreActedOn() {
        var policy = new PiiPolicy(PiiMode.BLOCK, EnumSet.of(PiiCategory.SECRET));

        assertThat(PiiShield.screen(emailChat(), policy)).isInstanceOf(PiiScreening.Passed.class);
    }

    @Test
    void redactsEmbeddingInputs() {
        var request = new EmbeddingRequest("embed", List.of("doc for a@b.io", "plain"), 256);

        var passed = (PiiScreening.Passed<EmbeddingRequest>) PiiShield.screen(request, PiiPolicy.of(PiiMode.REDACT));

        assertThat(passed.request()).isEqualTo(new EmbeddingRequest("embed", List.of("doc for [EMAIL_1]", "plain"), 256));
        assertThat(passed.detections()).isEqualTo(Map.of(PiiCategory.EMAIL, 1L));
    }

    @Test
    void blocksEmbeddingInputsContainingPii() {
        var request = new EmbeddingRequest("embed", List.of("ssn 123-45-6789"), null);

        assertThat(PiiShield.screen(request, PiiPolicy.of(PiiMode.BLOCK)))
                .isEqualTo(new PiiScreening.Blocked<EmbeddingRequest>(Map.of(PiiCategory.SSN, 1L)));
    }

    @Test
    void offPassesEmbeddingsThrough() {
        var request = new EmbeddingRequest("embed", List.of("a@b.io"), null);

        assertThat(PiiShield.screen(request, PiiPolicy.OFF)).isEqualTo(new PiiScreening.Passed<>(request, PiiVault.EMPTY, Map.of()));
    }

    @Test
    void redactScansTextOnlyAndPassesAttachmentsThroughUnscanned() {
        var image = com.aether.gateway.core.domain.Attachment.inline(
                com.aether.gateway.core.domain.Attachment.Kind.IMAGE, "image/png", "iVBORw0KGgo=");
        var request = chat(new ChatMessage("user", "I am a@b.io").withAttachments(List.of(image)));

        var passed = (PiiScreening.Passed<ChatCompletionRequest>) PiiShield.screen(request, PiiPolicy.of(PiiMode.REDACT));

        assertThat(passed.request().messages().getFirst().content()).isEqualTo("I am [EMAIL_1]");
        assertThat(passed.request().messages().getFirst().attachments()).containsExactly(image);
    }

    @Test
    void redactedMessagesKeepTheFlagsOfTheToolResultsTheyHeld() {
        ChatCompletionRequest flagged = emailChat().withToolResultFlags(List.of("a-rule"));

        PiiScreening<ChatCompletionRequest> screened = PiiShield.screen(flagged, PiiPolicy.of(PiiMode.REDACT));

        assertThat(((PiiScreening.Passed<ChatCompletionRequest>) screened).request().toolResultFlags()).containsExactly("a-rule");
    }
}
