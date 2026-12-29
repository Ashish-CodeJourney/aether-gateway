package com.example.support;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
                .isInstanceOfSatisfying(AssistantUnavailableException.class,
                        failure -> assertThat(failure.code()).isEqualTo("stream_timeout"));
        assertThat(cancelled).isTrue();
    }

    private SupportAssistant assistant() {
        return Assistants.assistantOn(gateway);
    }
}
