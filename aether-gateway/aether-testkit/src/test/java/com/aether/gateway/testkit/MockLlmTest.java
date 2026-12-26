package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockLlmTest {

    private static ChatCompletionResponse completionOf(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        return ((ProviderResponse.Completion) response).response();
    }

    private static String textOf(ProviderResponse response) {
        return completionOf(response).choices().get(0).message().content();
    }

    @Test
    void isRegisteredUnderTheNameItWasGiven() {
        assertThat(MockLlm.named("primary").providerName()).isEqualTo("primary");
    }

    @Test
    void repliesWithAFixedResponseToEveryRequest() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("Refund approved");

        assertThat(textOf(llm.invoke(Requests.user("Can I get a refund?")))).isEqualTo("Refund approved");
        assertThat(textOf(llm.invoke(Requests.user("And again?")))).isEqualTo("Refund approved");
    }

    @Test
    void aReplyLooksLikeAProviderCompletion() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("Refund approved");

        ChatCompletionResponse response = completionOf(llm.invoke(Requests.user("gpt-4o", "Can I get a refund?")));

        assertThat(response.object()).isEqualTo("chat.completion");
        assertThat(response.id()).isEqualTo("mock-primary-1");
        assertThat(response.model()).isEqualTo("gpt-4o");
        assertThat(response.choices()).hasSize(1);
        assertThat(response.choices().get(0).message().role()).isEqualTo("assistant");
        assertThat(response.choices().get(0).finishReason()).isEqualTo("stop");
    }

    @Test
    void estimatesTokenUsageFromTextLengthUnlessTheReplyStatesIt() {
        MockLlm estimated = MockLlm.named("a").alwaysReplies("12345678");
        MockLlm stated = MockLlm.named("b").alwaysReplies(Reply.text("12345678").usage(12, 4));

        assertThat(completionOf(estimated.invoke(Requests.user("1234567890123456"))).usage()).isEqualTo(Usage.of(4, 2));
        assertThat(completionOf(stated.invoke(Requests.user("1234567890123456"))).usage()).isEqualTo(Usage.of(12, 4));
    }

    @Test
    void aReplyCanStateItsFinishReasonAndModel() {
        MockLlm llm = MockLlm.named("primary")
                .alwaysReplies(Reply.text("Once upon a").finishReason("length").model("gpt-4o-2024-08-06"));

        ChatCompletionResponse response = completionOf(llm.invoke(Requests.user("Tell me a story")));

        assertThat(response.choices().get(0).finishReason()).isEqualTo("length");
        assertThat(response.model()).isEqualTo("gpt-4o-2024-08-06");
    }

    @Test
    void choosesTheReplyByWhatTheLastUserMessageContains() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
        llm.when(request().lastUserMessageContains("invoice")).thenReply("Invoice sent");

        assertThat(textOf(llm.invoke(Requests.user("Where is my invoice?")))).isEqualTo("Invoice sent");
        assertThat(textOf(llm.invoke(Requests.user("I want a refund")))).isEqualTo("Refund approved");
    }

    @Test
    void theFirstMatchingRuleWinsSoACatchAllGoesLast() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
        llm.when(anyRequest()).thenReply("How can I help?");

        assertThat(textOf(llm.invoke(Requests.user("refund please")))).isEqualTo("Refund approved");
        assertThat(textOf(llm.invoke(Requests.user("hello")))).isEqualTo("How can I help?");
    }

    @Test
    void matchesOnModelRegexSystemPromptAndWholePrompt() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().model("gpt-4o-mini")).thenReply("mini");
        llm.when(request().lastUserMessageMatches("order #\\d+")).thenReply("order");
        llm.when(request().systemPromptContains("pirate")).thenReply("Arr");
        llm.when(request().promptContains("earlier turn")).thenReply("history");
        llm.when(request().promptMatches("\\bsecret\\b")).thenReply("secret");

        var pirate = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("system", "Talk like a pirate"), new ChatMessage("user", "hi")), false);
        var history = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "an earlier turn"), new ChatMessage("assistant", "ok"), new ChatMessage("user", "hi")), false);
        var secret = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("assistant", "the secret is out"), new ChatMessage("user", "hi")), false);

        assertThat(textOf(llm.invoke(Requests.user("gpt-4o-mini", "hi")))).isEqualTo("mini");
        assertThat(textOf(llm.invoke(Requests.user("Where is order #42?")))).isEqualTo("order");
        assertThat(textOf(llm.invoke(pirate))).isEqualTo("Arr");
        assertThat(textOf(llm.invoke(history))).isEqualTo("history");
        assertThat(textOf(llm.invoke(secret))).isEqualTo("secret");
    }

    @Test
    void aRegexMatchesAnywhereUnlessItIsAnchored() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().lastUserMessageMatches("^refund$")).thenReply("exact");
        llm.when(request().lastUserMessageMatches("refund")).thenReply("somewhere");

        assertThat(textOf(llm.invoke(Requests.user("refund")))).isEqualTo("exact");
        assertThat(textOf(llm.invoke(Requests.user("a refund please")))).isEqualTo("somewhere");
    }

    @Test
    void aSpecCombinesItsConditionsSoAllMustHold() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().model("gpt-4o").lastUserMessageContains("refund")).thenReply("Refund approved");
        llm.when(anyRequest()).thenReply("other");

        assertThat(textOf(llm.invoke(Requests.user("gpt-4o", "refund")))).isEqualTo("Refund approved");
        assertThat(textOf(llm.invoke(Requests.user("gpt-4o-mini", "refund")))).isEqualTo("other");
    }

    @Test
    void matchesOnACustomPredicateOverTheDomainRequest() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().matching("has two or more messages", r -> r.messages().size() >= 2)).thenReply("long");
        llm.when(r -> r.temperature() != null && r.temperature() == 0.0).thenReply("deterministic");

        var twoTurns = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "a"), new ChatMessage("user", "b")), false);
        var zeroTemperature = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "a")), false, 0.0, null);

        assertThat(textOf(llm.invoke(twoTurns))).isEqualTo("long");
        assertThat(textOf(llm.invoke(zeroTemperature))).isEqualTo("deterministic");
    }

    @Test
    void scriptsASequenceWhoseLastStepRepeats() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(anyRequest()).thenReply("first").thenReply("second");

        assertThat(textOf(llm.invoke(Requests.user("1")))).isEqualTo("first");
        assertThat(textOf(llm.invoke(Requests.user("2")))).isEqualTo("second");
        assertThat(textOf(llm.invoke(Requests.user("3")))).isEqualTo("second");
    }

    @Test
    void aSequenceCanMixFailuresAndReplies() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(anyRequest()).thenFail(Failure.serviceUnavailable()).thenReply("recovered");

        assertThat(llm.invoke(Requests.user("1"))).isInstanceOf(ProviderResponse.ProviderError.class);
        assertThat(textOf(llm.invoke(Requests.user("2")))).isEqualTo("recovered");
    }

    @Test
    void eachRuleKeepsItsOwnPlaceInItsSequence() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().lastUserMessageContains("a")).thenReply("a1").thenReply("a2");
        llm.when(request().lastUserMessageContains("b")).thenReply("b1").thenReply("b2");

        assertThat(textOf(llm.invoke(Requests.user("a")))).isEqualTo("a1");
        assertThat(textOf(llm.invoke(Requests.user("b")))).isEqualTo("b1");
        assertThat(textOf(llm.invoke(Requests.user("a")))).isEqualTo("a2");
    }

    @Test
    void computesAReplyFromTheRequest() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(anyRequest()).thenAnswer(r -> Reply.text("You said: " + r.messages().get(0).content()));

        assertThat(textOf(llm.invoke(Requests.user("hello")))).isEqualTo("You said: hello");
    }

    @Test
    void repliesWithAToolCallWhenTheRequestOffersTheTool() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{\"id\":42}");

        ChatCompletionResponse response = completionOf(
                llm.invoke(Requests.withTools("Where is order 42?", Requests.toolDefinition("lookup_order"))));

        assertThat(response.choices().get(0).finishReason()).isEqualTo("tool_calls");
        assertThat(response.choices().get(0).message().content()).isEmpty();
        assertThat(response.choices().get(0).message().toolCalls())
                .containsExactly(new ToolCall("call_1", "function", "lookup_order", "{\"id\":42}"));
    }

    @Test
    void doesNotMatchAToolTheRequestDoesNotOffer() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{}");
        llm.when(anyRequest()).thenReply("no tool");

        assertThat(textOf(llm.invoke(Requests.withTools("hi", Requests.toolDefinition("lookup_order_history"))))).isEqualTo("no tool");
    }

    @Test
    void aReplyCanCarryTextAndSeveralToolCalls() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(
                Reply.text("Checking both").andToolCall("lookup_order", "{\"id\":1}").andToolCall("lookup_order", "{\"id\":2}"));

        ChatMessage message = completionOf(llm.invoke(Requests.user("orders 1 and 2"))).choices().get(0).message();

        assertThat(message.content()).isEqualTo("Checking both");
        assertThat(message.toolCalls()).extracting(ToolCall::id).containsExactly("call_1", "call_2");
        assertThat(message.toolCalls()).extracting(ToolCall::argumentsJson).containsExactly("{\"id\":1}", "{\"id\":2}");
    }

    @Test
    void failsLoudlyOnARequestNoRuleMatchesListingTheScriptedRules() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().model("gpt-4o").lastUserMessageContains("refund")).thenReply("Refund approved");
        llm.when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{}").thenFail(Failure.rateLimited());

        assertThatThrownBy(() -> llm.invoke(Requests.user("gpt-4o", "Where is my order?")))
                .isInstanceOf(UnmatchedRequestError.class)
                .isInstanceOf(AssertionError.class)
                .hasMessage("""
                        MockLlm "primary" received a chat request that no scripted rule matches.

                        Request:
                          model: gpt-4o
                          stream: false
                          user: "Where is my order?"

                        Scripted rules, in order:
                          1. when model is "gpt-4o" and last user message contains "refund" -> reply "Refund approved"
                          2. when request offers tool "lookup_order" -> tool call lookup_order, then fail with 429 Too Many Requests

                        Add a rule that matches this request, or a catch-all: when(anyRequest()).thenReply(...)""");
    }

    @Test
    void failsLoudlyWhenNothingIsScripted() {
        MockLlm llm = MockLlm.named("primary");

        assertThatThrownBy(() -> llm.invoke(Requests.user("hello")))
                .isInstanceOf(UnmatchedRequestError.class)
                .hasMessageContaining("Scripted rules, in order:\n  (none)")
                .hasMessageContaining("Script one first: alwaysReplies(...) or when(...).thenReply(...)");
    }

    @Test
    void remembersUnmatchedRequestsSoATestThatSwallowedTheErrorCanStillFail() {
        MockLlm llm = MockLlm.named("primary");

        assertThatThrownBy(() -> llm.invoke(Requests.user("hello"))).isInstanceOf(UnmatchedRequestError.class);

        assertThat(llm.unmatchedRequests()).hasSize(1);
        assertThat(llm.unmatchedRequests().get(0).request()).isEqualTo(Requests.user("hello"));
    }

    @Test
    void recordsEveryRequestItReceivedInOrder() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("ok");

        llm.invoke(Requests.user("first"));
        llm.invoke(Requests.user("second"));

        assertThat(llm.callCount()).isEqualTo(2);
        assertThat(llm.requests()).containsExactly(Requests.user("first"), Requests.user("second"));
        assertThat(llm.lastRequest()).isEqualTo(Requests.user("second"));
    }

    @Test
    void recordsARequestEvenWhenNoRuleMatchesIt() {
        MockLlm llm = MockLlm.named("primary");

        assertThatThrownBy(() -> llm.invoke(Requests.user("hello"))).isInstanceOf(UnmatchedRequestError.class);

        assertThat(llm.requests()).containsExactly(Requests.user("hello"));
    }

    @Test
    void resetForgetsRulesAndHistory() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("ok");
        llm.invoke(Requests.user("first"));

        llm.reset();

        assertThat(llm.requests()).isEmpty();
        assertThatThrownBy(() -> llm.invoke(Requests.user("again"))).isInstanceOf(UnmatchedRequestError.class);
    }

    @Test
    void aReplyTakesItsLatencyOnTheVirtualClockWithoutSleeping() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("slow").after(Duration.ofSeconds(30)));
        Instant before = llm.clock().instant();
        long startedNanos = System.nanoTime();

        llm.invoke(Requests.user("hi"));

        assertThat(Duration.between(before, llm.clock().instant())).isEqualTo(Duration.ofSeconds(30));
        assertThat(Duration.ofNanos(System.nanoTime() - startedNanos)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void stampsResponsesWithTheVirtualClock() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("ok");

        long created = completionOf(llm.invoke(Requests.user("hi"))).created();

        assertThat(created).isEqualTo(llm.clock().instant().getEpochSecond());
    }

    @Test
    void doesNotSupportEmbeddingsUntilScripted() {
        MockLlm llm = MockLlm.named("primary");

        EmbeddingOutcome outcome = llm.embed(new EmbeddingRequest("embed-small", List.of("hello"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class,
                failure -> assertThat(failure.isUnsupported()).isTrue());
    }

    @Test
    void embedsDeterministicallyWithTheDimensionsAsked() {
        MockLlm llm = MockLlm.named("primary").embeds(8);
        EmbeddingRequest request = new EmbeddingRequest("embed-small", List.of("hello", "world"), null);

        EmbeddingOutcome.Success first = (EmbeddingOutcome.Success) llm.embed(request);
        EmbeddingOutcome.Success second = (EmbeddingOutcome.Success) llm.embed(request);

        assertThat(first.response().model()).isEqualTo("embed-small");
        assertThat(first.response().data()).hasSize(2);
        assertThat(first.response().data().get(0).vector()).hasSize(8);
        assertThat(first.response().data().get(0).vector()).isNotEqualTo(first.response().data().get(1).vector());
        assertThat(first.response()).isEqualTo(second.response());
        assertThat(first.response().promptTokens()).isEqualTo(request.estimatedPromptTokens());
        assertThat(llm.embeddingRequests()).containsExactly(request, request);
    }

    @Test
    void embedsWithTheRequestsOwnDimensionsWhenItStatesThem() {
        MockLlm llm = MockLlm.named("primary").embeds(8);

        EmbeddingOutcome.Success outcome = (EmbeddingOutcome.Success) llm.embed(new EmbeddingRequest("embed-small", List.of("hello"), 3));

        assertThat(outcome.response().data().get(0).vector()).hasSize(3);
    }

    @Test
    void embedsWithAFunctionOfTheText() {
        MockLlm llm = MockLlm.named("primary").embedsWith(text -> List.of((float) text.length()));

        EmbeddingOutcome.Success outcome = (EmbeddingOutcome.Success) llm.embed(new EmbeddingRequest("embed-small", List.of("abc"), null));

        assertThat(outcome.response().data().get(0).vector()).containsExactly(3.0f);
    }

    @Test
    void failsEmbeddingsLikeAProviderWould() {
        MockLlm llm = MockLlm.named("primary").embeddingsFail(Failure.rateLimited());

        EmbeddingOutcome outcome = llm.embed(new EmbeddingRequest("embed-small", List.of("hello"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failure -> {
            assertThat(failure.error().httpStatus()).isEqualTo(429);
            assertThat(failure.error().retryable()).isTrue();
        });
    }
}
