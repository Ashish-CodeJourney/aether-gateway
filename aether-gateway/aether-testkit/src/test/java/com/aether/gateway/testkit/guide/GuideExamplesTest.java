package com.aether.gateway.testkit.guide;

import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.CircuitSettings;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import com.aether.gateway.testkit.UnmatchedRequestError;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.RequestMatchers.request;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The snippets of docs/guides/testkit.md, so the guide cannot describe an API that does not exist or behave differently. */
class GuideExamplesTest {

    @Test
    void scriptingAProvider() {
        MockLlm llm = MockLlm.named("primary");

        llm.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
        llm.when(request().model("gpt-4o-mini").hasTool("lookup_order"))
                .thenToolCall("lookup_order", "{\"id\":42}");
        llm.when(anyRequest())
                .thenFail(Failure.rateLimited())
                .thenReply(Reply.text("Second time lucky").usage(12, 4).finishReason("stop"));

        AetherTestGateway gateway = AetherTestGateway.builder().provider(llm).maxRetriesPerProvider(1).build();

        assertThat(gateway.chat("gpt-4o", "I want a refund").text()).isEqualTo("Refund approved");
        assertThat(gateway.chat(ChatCompletionRequest.builder("gpt-4o-mini")
                .user("Where is order 42?")
                .tool("lookup_order", "Look up an order", "{\"type\":\"object\"}")
                .build()).toolCalls())
                .singleElement()
                .satisfies(call -> assertThat(call.functionName()).isEqualTo("lookup_order"));
        assertThat(gateway.chat("gpt-4o", "Hello").text()).isEqualTo("Second time lucky");
        assertThatAether(gateway).attempted("primary", "primary").tokenUsage(12, 4);
    }

    @Test
    void aProviderThatSaysHowLongToWait() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.rateLimited(Duration.ofSeconds(7)));
        AetherTestGateway gateway = AetherTestGateway.of(primary, MockLlm.named("fallback").alwaysReplies("hi"));

        gateway.chat("gpt-4o", "hello");
        assertThatAether(gateway).askedToWait("primary", Duration.ofSeconds(7)).usedProvider("fallback");

        gateway.chat("gpt-4o", "again");                 // tries "fallback" first: waiting_retry_after
        gateway.clock().advance(Duration.ofSeconds(7));  // now it may be called again

        assertThat(primary.callCount()).isEqualTo(1);
        gateway.chat("gpt-4o", "once more");
        assertThat(primary.callCount()).isEqualTo(2);
    }

    @Test
    void theUnmatchedRequestMessageShownInTheGuide() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");

        assertThatThrownBy(() -> llm.invoke(ChatCompletionRequest.builder("gpt-4o").user("What is the weather?").build()))
                .isInstanceOf(UnmatchedRequestError.class)
                .hasMessage("""
                        MockLlm "primary" received a chat request that no scripted rule matches.

                        Request:
                          model: gpt-4o
                          stream: false
                          user: "What is the weather?"

                        Scripted rules, in order:
                          1. when last user message contains "refund" -> reply "Refund approved"

                        Add a rule that matches this request, or a catch-all: when(anyRequest()).thenReply(...)""");
    }

    @Test
    void streams() {
        MockLlm slow = MockLlm.named("slow").alwaysReplies(Reply.text("one two three four")
                .streamedAs(Streaming.byWord().delayBetweenChunks(Duration.ofSeconds(2))));
        MockLlm dropping = MockLlm.named("dropping").alwaysReplies("one two three four")
                .streamsAs(Streaming.chunks(3).dropAfter(2));
        MockLlm garbling = MockLlm.named("garbling").alwaysReplies("one two three four")
                .streamsAs(Streaming.chunkSize(8).failAfter(1, Failure.malformedResponse()));

        AetherTestGateway slowGateway = AetherTestGateway.of(slow);
        assertThat(slowGateway.stream("gpt-4o", "count").text()).isEqualTo("one two three four");
        assertThat(slowGateway.lastCall().duration()).isGreaterThanOrEqualTo(Duration.ofSeconds(6));

        assertThat(AetherTestGateway.of(dropping).stream("gpt-4o", "count").completed()).isFalse();
        assertThat(AetherTestGateway.of(garbling).stream("gpt-4o", "count").error()).get()
                .isInstanceOfSatisfying(ProviderStreamException.class, failure -> assertThat(failure.errorCode()).isEqualTo("provider_invalid_response"));
    }

    @Test
    void theBuilder() {
        MockLlm openai = MockLlm.named("openai").alwaysReplies("from openai");
        MockLlm anthropic = MockLlm.named("anthropic").alwaysReplies(Reply.text("from anthropic").usage(1_000, 500));
        MockLlm local = MockLlm.named("local").alwaysReplies("from local");

        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(openai, anthropic, local)
                .route("smart", "anthropic", "openai")
                .maxRetriesPerProvider(1)
                .timeoutBudget(Duration.ofSeconds(10))
                .circuitBreaker(CircuitSettings.opensAfter(3).openFor(Duration.ofMinutes(1)))
                .price("anthropic", "smart", "3.00", "15.00")
                .monthlyTokenBudget(50_000)
                .build();

        assertThat(gateway.chat("smart", "hello").text()).isEqualTo("from anthropic");
        assertThatAether(gateway).usedProvider("anthropic").estimatedCostAtMost("0.0105");
        assertThat(gateway.chat("gpt-4o", "hello").error()).hasValueSatisfying(error -> assertThat(error.errorCode()).isEqualTo("unknown_route"));
    }
}
