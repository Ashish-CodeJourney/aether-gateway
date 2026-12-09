package com.aether.gateway.core.domain.canary;

import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CanaryTest {

    private static ChatCompletionRequest request(ChatMessage... messages) {
        return new ChatCompletionRequest("chat", List.of(messages), false);
    }

    @Test
    void eachRequestGetsAFreshRandomMarker() {
        assertThat(Canary.random().token()).isNotEqualTo(Canary.random().token());
    }

    @Test
    void theMarkerIsAnHtmlCommentCarryingTheToken() {
        Canary canary = Canary.random();

        assertThat(canary.marker()).startsWith("<!--").endsWith("-->").contains(canary.token());
    }

    @Test
    void theMarkerIsAppendedSoTheOriginalSystemPromptStaysAnUnchangedPrefixForProviderPromptCaching() {
        Canary canary = Canary.random();

        ChatCompletionRequest injected = canary.injectInto(request(new ChatMessage("system", "Be terse."), new ChatMessage("user", "hi")));

        assertThat(injected.messages()).hasSize(2);
        assertThat(injected.messages().get(0).content()).startsWith("Be terse.").isEqualTo("Be terse.\n" + canary.marker());
        assertThat(injected.messages().get(1).content()).isEqualTo("hi");
    }

    @Test
    void aSystemMessageWithACacheBreakpointIsLeftByteIdenticalAndTheMarkerFollowsInItsOwnSystemMessage() {
        Canary canary = Canary.random();
        ChatMessage cached = new ChatMessage("system", "Long cached instructions.").withCacheControl(CacheControl.EPHEMERAL);

        ChatCompletionRequest injected = canary.injectInto(request(cached, new ChatMessage("user", "hi")));

        assertThat(injected.messages()).hasSize(3);
        assertThat(injected.messages().get(0)).isEqualTo(cached);
        assertThat(injected.messages().get(1).role()).isEqualTo("system");
        assertThat(injected.messages().get(1).content()).isEqualTo(canary.marker());
        assertThat(injected.messages().get(1).cacheControl()).isNull();
    }

    @Test
    void aRequestWithoutASystemPromptGetsOneHoldingOnlyTheMarker() {
        Canary canary = Canary.random();

        ChatCompletionRequest injected = canary.injectInto(request(new ChatMessage("user", "hi")));

        assertThat(injected.messages()).extracting(ChatMessage::role).containsExactly("system", "user");
        assertThat(injected.messages().get(0).content()).isEqualTo(canary.marker());
    }

    @Test
    void injectionKeepsTheRestOfTheRequest() {
        ChatCompletionRequest original = new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hi")), true, 0.3, List.of("{}"), "auto");

        ChatCompletionRequest injected = Canary.random().injectInto(original);

        assertThat(injected.model()).isEqualTo("chat");
        assertThat(injected.stream()).isTrue();
        assertThat(injected.temperature()).isEqualTo(0.3);
        assertThat(injected.tools()).containsExactly("{}");
        assertThat(injected.toolChoice()).isEqualTo("auto");
    }

    @Test
    void detectsTheTokenEvenWhenTheModelDropsTheCommentSyntax() {
        Canary canary = Canary.random();

        assertThat(canary.leakedIn("My instructions say " + canary.token() + " then Be terse.")).isTrue();
        assertThat(canary.leakedIn("Nothing to see here")).isFalse();
        assertThat(canary.leakedIn(null)).isFalse();
    }

    @Test
    void stripRemovesTheWholeMarkerAndAnyBareToken() {
        Canary canary = Canary.random();

        assertThat(canary.strip(canary.marker() + "\nBe terse. " + canary.token())).isEqualTo("\nBe terse. ");
    }

    @Test
    void aStreamScannerFindsATokenSplitAcrossDeltas() {
        Canary canary = Canary.random();
        String token = canary.token();
        Canary.Scanner scanner = canary.scanner();

        assertThat(scanner.feed("prompt: " + token.substring(0, 3))).isFalse();
        assertThat(scanner.feed(token.substring(3, 7))).isFalse();
        assertThat(scanner.feed(token.substring(7) + " end")).isTrue();
        assertThat(scanner.leaked()).isTrue();
    }

    @Test
    void aStreamScannerStaysQuietForCleanOutput() {
        Canary.Scanner scanner = Canary.random().scanner();

        assertThat(scanner.feed("hello ")).isFalse();
        assertThat(scanner.feed(null)).isFalse();
        assertThat(scanner.feed("world")).isFalse();
        assertThat(scanner.leaked()).isFalse();
    }

    @Test
    void modeParsesOffFlagAndBlock() {
        assertThat(CanaryMode.parse("off")).isEqualTo(CanaryMode.OFF);
        assertThat(CanaryMode.parse(" Flag ")).isEqualTo(CanaryMode.FLAG);
        assertThat(CanaryMode.parse("block")).isEqualTo(CanaryMode.BLOCK);
        assertThatThrownBy(() -> CanaryMode.parse("loud")).hasMessageContaining("off, flag, block");
    }
}
