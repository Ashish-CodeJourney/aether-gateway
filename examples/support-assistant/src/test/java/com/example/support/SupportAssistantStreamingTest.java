package com.example.support;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

@AetherTest(maxRetriesPerProvider = 1)
class SupportAssistantStreamingTest {

    AetherTestGateway gateway;

    @AetherMock("primary")
    MockLlm primary;

    @AetherMock("fallback")
    MockLlm fallback;

    private final List<String> pieces = new CopyOnWriteArrayList<>();

    @Test
    void streamsTheAnswerPieceByPieceAndSummarisesItAtTheEnd() {
        primary.alwaysReplies(Reply.text("Your parcel is on its way.").usage(1_000, 500).streamedAs(Streaming.byWord()));

        SupportAnswer answer = assistant().stream("Where is my parcel?", pieces::add);

        assertThat(pieces).containsExactly("Your ", "parcel ", "is ", "on ", "its ", "way.");
        assertThat(answer.answer()).isEqualTo("Your parcel is on its way.");
        assertThat(answer.provider()).isEqualTo("primary");
        assertThat(answer.usage()).isEqualTo(new TokenUsage(1_000, 500, 1_500));
        assertThat(answer.estimatedCostUsd()).hasValueSatisfying(cost -> assertThat(cost).isEqualByComparingTo("0.002"));
        assertThatAether(gateway).usedProvider("primary").madeNoExternalProviderCalls();
    }

    @Test
    void runsAToolTheModelAsksForMidStreamAndStreamsTheFinalAnswer() {
        primary.when(anyRequest())
                .thenToolCall("lookup_order", "{\"orderId\":\"A-1002\"}")
                .thenReply(Reply.text("Order A-1002 is being prepared.").streamedAs(Streaming.byWord()));

        SupportAnswer answer = assistant().stream("Where is my order A-1002?", pieces::add);

        assertThat(String.join("", pieces)).isEqualTo("Order A-1002 is being prepared.");
        assertThat(answer.answer()).isEqualTo("Order A-1002 is being prepared.");
        assertThat(answer.toolsUsed()).containsExactly("lookup_order");
        assertThat(answer.llmCalls()).isEqualTo(2);
        assertThat(primary.lastRequest().stream()).isTrue();
        assertThat(primary.lastRequest().messages().getLast().content()).contains("\"status\":\"PROCESSING\"");
    }

    @Test
    void streamsFromTheFallbackWhenThePrimaryFailsBeforeItsFirstPiece() {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies(Reply.text("We open at 9am.").streamedAs(Streaming.byWord()));

        SupportAnswer answer = assistant().stream("When do you open?", pieces::add);

        assertThat(String.join("", pieces)).isEqualTo("We open at 9am.");
        assertThat(answer.provider()).isEqualTo("fallback");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback");
    }

    @Test
    void reportsAStreamThatBreaksPartWayAfterDeliveringWhatArrived() {
        primary.alwaysReplies(Reply.text("one two three four").streamedAs(Streaming.byWord().dropAfter(2)));
        fallback.alwaysReplies("never asked");

        assertThatThrownBy(() -> assistant().stream("Count to four", pieces::add)).isInstanceOf(AssistantUnavailableException.class);

        assertThat(pieces).containsExactly("one ", "two ");
        assertThat(fallback.callCount()).isZero();
    }

    @Test
    void stopsReadingTheStreamWhenTheListenerFails() {
        primary.alwaysReplies(Reply.text("one two three four").streamedAs(Streaming.byWord()));

        assertThatThrownBy(() -> assistant().stream("Count to four", piece -> {
            pieces.add(piece);
            if (pieces.size() == 2) {
                throw new IllegalStateException("the customer closed the page");
            }
        })).isInstanceOf(IllegalStateException.class).hasMessage("the customer closed the page");

        assertThat(pieces).containsExactly("one ", "two ");
    }

    /** Real providers send a tool call's arguments in fragments; the mock sends them whole, so this stream is hand-made. */
    @Test
    void putsAToolCallBackTogetherFromItsFragments() {
        primary.alwaysReplies("Order A-1003 was delivered.");
        ChatStreamUseCase fragmented = request -> request.messages().getLast().role().equals("tool")
                ? gateway.stream(request)
                : streamOf(
                        new StreamChunk("c1", 0, "", false, List.of(new ToolCallDelta(0, "call_7", "lookup_order", "")), null),
                        new StreamChunk("c1", 1, "", false, List.of(new ToolCallDelta(0, null, null, "{\"orderId\":")), null),
                        new StreamChunk("c1", 2, "", false, List.of(new ToolCallDelta(0, null, null, "\"A-1003\"}")), null),
                        new StreamChunk("c1", 3, "", true, List.of(), "tool_calls"));

        SupportAnswer answer = Assistants.assistantOn(gateway, fragmented).stream("Where is my order A-1003?", pieces::add);

        assertThat(answer.answer()).isEqualTo("Order A-1003 was delivered.");
        assertThat(answer.toolsUsed()).containsExactly("lookup_order");
        ChatMessage toolResult = primary.lastRequest().messages().getLast();
        assertThat(toolResult.toolCallId()).isEqualTo("call_7");
        assertThat(toolResult.content()).contains("\"status\":\"DELIVERED\"");
    }

    @Test
    void reportsAStreamThatFailsForAnUnknownReasonAsUnavailable() {
        ChatStreamUseCase broken = request -> subscriber -> {
            subscriber.onSubscribe(NO_OP);
            subscriber.onError(new IllegalStateException("connection pool shut down"));
        };

        assertThatThrownBy(() -> Assistants.assistantOn(gateway, broken).stream("Hello?", pieces::add))
                .isInstanceOf(AssistantUnavailableException.class)
                .hasMessageContaining("connection pool shut down");
    }

    @Test
    void givesUpOnAStreamThatGoesSilent() {
        AtomicBoolean cancelled = new AtomicBoolean();
        ChatStreamUseCase silent = request -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {
            }

            @Override
            public void cancel() {
                cancelled.set(true);
            }
        });

        assertThatThrownBy(() -> Assistants.assistantOn(gateway, silent).stream("Hello?", pieces::add))
                .isInstanceOf(AssistantUnavailableException.class)
                .hasMessageContaining("no reply");
        assertThat(cancelled).isTrue();
    }

    private static final Flow.Subscription NO_OP = new Flow.Subscription() {
        @Override
        public void request(long n) {
        }

        @Override
        public void cancel() {
        }
    };

    private static Flow.Publisher<StreamChunk> streamOf(StreamChunk... chunks) {
        return subscriber -> {
            subscriber.onSubscribe(NO_OP);
            List.of(chunks).forEach(subscriber::onNext);
            subscriber.onComplete();
        };
    }

    private SupportAssistant assistant() {
        return Assistants.assistantOn(gateway);
    }
}
