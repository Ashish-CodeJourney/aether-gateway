package com.aether.gateway.core.domain.optimise;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromptOptimiserTest {

    private static final PromptOptimiser OPTIMISER = new PromptOptimiser(json -> json.replace("\"description\":\"long\",", ""));

    private static ChatCompletionRequest request(List<ChatMessage> messages, Integer maxTokens, List<String> tools) {
        return new ChatCompletionRequest("m", messages, false, null, tools, null, null,
                new GenerationOptions(maxTokens, List.of(), null, null, null));
    }

    private static ChatCompletionRequest request(ChatMessage... messages) {
        return request(List.of(messages), null, List.of());
    }

    private static OptimisationSettings only(Integer outputCap, boolean whitespace, boolean dedupe, Integer compactAbove) {
        return new OptimisationSettings(outputCap, whitespace, dedupe, compactAbove);
    }

    @Test
    void withEverythingOffTheRequestIsReturnedUntouched() {
        ChatCompletionRequest original = request(new ChatMessage("user", "a    b"));

        OptimisedRequest result = OPTIMISER.optimise(original, OptimisationSettings.OFF);

        assertThat(result.request()).isSameAs(original);
        assertThat(result.applied()).isEmpty();
        assertThat(result.headerValue()).isEmpty();
    }

    @Test
    void aRewrittenRequestKeepsItsCustomerAndFeatureAttribution() {
        var attribution = com.aether.gateway.core.domain.RequestAttribution.fromHeaders("acme", "search");
        OptimisedRequest result = OPTIMISER.optimise(
                request(new ChatMessage("user", "hi")).withAttribution(attribution), only(512, true, false, null));

        assertThat(result.request().attribution()).isEqualTo(attribution);
    }

    @Test
    void outputCapAppliesADefaultMaxTokensWhenTheClientSentNone() {
        OptimisedRequest result = OPTIMISER.optimise(request(new ChatMessage("user", "hi")), only(512, false, false, null));

        assertThat(result.request().options().maxTokens()).isEqualTo(512);
        assertThat(result.headerValue()).contains("output_cap");
    }

    @Test
    void outputCapNeverChangesAClientSetMaxTokensEvenWhenItIsHigher() {
        ChatCompletionRequest original = request(List.of(new ChatMessage("user", "hi")), 4000, List.of());

        OptimisedRequest result = OPTIMISER.optimise(original, only(512, false, false, null));

        assertThat(result.request().options().maxTokens()).isEqualTo(4000);
        assertThat(result.applied()).isEmpty();
    }

    @Test
    void whitespaceCollapsesRunsInProseButLeavesCodeFencesAndIndentationAlone() {
        String code = "```python\ndef f():\n    return  1\n\n\n\n```";
        String text = "Please   review\t\tthis.   \n\n\n\n\n" + code + "\n  indented   line";

        OptimisedRequest result = OPTIMISER.optimise(request(new ChatMessage("user", text)), only(null, true, false, null));

        assertThat(result.request().messages().getFirst().content())
                .isEqualTo("Please review this.\n\n" + code + "\n  indented line");
        assertThat(result.applied()).singleElement().satisfies(step -> {
            assertThat(step.step()).isEqualTo("whitespace");
            assertThat(step.tokensSaved()).isPositive();
        });
    }

    @Test
    void whitespaceLeavesAnUnclosedFenceUntouchedToTheEnd() {
        String text = "a  b\n```\nx    y";

        OptimisedRequest result = OPTIMISER.optimise(request(new ChatMessage("user", text)), only(null, true, false, null));

        assertThat(result.request().messages().getFirst().content()).isEqualTo("a b\n```\nx    y");
    }

    @Test
    void whitespaceNeverTouchesToolResultsOrToolCalls() {
        var call = new ToolCall("c1", "function", "read", "{\"path\":  \"a   b\"}");
        ChatCompletionRequest original = request(
                new ChatMessage("assistant", "", List.of(call), null),
                new ChatMessage("tool", "{\"x\":   1}", List.of(), "c1"));

        OptimisedRequest result = OPTIMISER.optimise(original, only(null, true, false, null));

        assertThat(result.request()).isEqualTo(original);
        assertThat(result.applied()).isEmpty();
    }

    @Test
    void dedupeSystemDropsExactDuplicateSystemMessagesKeepingTheFirst() {
        ChatCompletionRequest original = request(
                new ChatMessage("system", "be brief"),
                new ChatMessage("user", "hi"),
                new ChatMessage("system", "be brief"),
                new ChatMessage("system", "be kind"));

        OptimisedRequest result = OPTIMISER.optimise(original, only(null, false, true, null));

        assertThat(result.request().messages()).extracting(ChatMessage::content).containsExactly("be brief", "hi", "be kind");
        assertThat(result.headerValue()).contains("dedupe_system");
    }

    @Test
    void dedupeSystemLeavesRepeatedUserMessagesAlone() {
        ChatCompletionRequest original = request(new ChatMessage("user", "again"), new ChatMessage("user", "again"));

        assertThat(OPTIMISER.optimise(original, only(null, false, true, null)).request()).isEqualTo(original);
    }

    @Test
    void compactToolSchemasOnlyTouchesToolsAboveTheThreshold() {
        String small = "{\"description\":\"long\",\"n\":1}";
        String large = "{\"description\":\"long\",\"n\":\"" + "x".repeat(200) + "\"}";
        ChatCompletionRequest original = request(List.of(new ChatMessage("user", "hi")), null, List.of(small, large));

        OptimisedRequest result = OPTIMISER.optimise(original, only(null, false, false, 100));

        assertThat(result.request().tools()).containsExactly(small, "{\"n\":\"" + "x".repeat(200) + "\"}");
        assertThat(result.headerValue()).contains("compact_tool_schemas");
    }

    @Test
    void appliedStepsAreListedInAFixedOrder() {
        ChatCompletionRequest original = request(
                new ChatMessage("system", "s"), new ChatMessage("system", "s"), new ChatMessage("user", "a  b"));

        OptimisedRequest result = OPTIMISER.optimise(original, only(256, true, true, null));

        assertThat(result.headerValue()).contains("output_cap,whitespace,dedupe_system");
    }
}
