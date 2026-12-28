package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionRequestBuilder;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.ToolCall;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Whatever type of provider answers, a collected stream is the answer the
 * same call gives without streaming, through a whole tool-calling round
 * trip. AnswerCostForEveryProviderTypeTest checks that every built-in
 * type is on the list used here.
 */
class CollectedStreamForEveryProviderTypeTest {

    @TempDir
    Path dir;

    @TestFactory
    Stream<DynamicTest> aCollectedStreamIsTheAnswerTheCallGivesWithoutStreaming() {
        return EveryProviderType.names().stream().map(provider -> DynamicTest.dynamicTest(provider, () ->
                EveryProviderType.withStarter(dir, new ToolCallStandIns(), (chat, streams, costs) -> {
                    ChatCompletionRequest question = ChatCompletionRequest.builder(EveryProviderType.routeTo(provider))
                            .user("Where is order 42, and what else did I order?")
                            .tool("lookup_order", "Look up an order", "{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"integer\"}}}")
                            .tool("list_orders", "List the orders", "{\"type\":\"object\",\"properties\":{\"page\":{\"type\":\"integer\"}}}")
                            .build();
                    StringBuilder shown = new StringBuilder();
                    StreamCollector collector = StreamCollector.onText(shown::append).within(Duration.ofSeconds(20));

                    Completion whole = answer(chat.complete(question));
                    Completion collected = answer(collector.collect(streams.stream(question.toBuilder().streamed().build())));

                    assertSameAnswer(collected, whole);
                    assertThat(shown).hasToString(whole.message().content());
                    assertThat(costs.estimate(collected)).isEqualTo(costs.estimate(whole));
                    if (!"echo".equals(provider)) {
                        assertThat(whole.message().content()).isEqualTo("Let me look.");
                        assertThat(collected.message().toolCalls()).extracting(ToolCall::functionName, ToolCall::argumentsJson)
                                .containsExactly(tuple("lookup_order", "{\"id\":42}"),
                                        tuple("list_orders", "{\"page\":1}"));
                    }

                    ChatCompletionRequest results = withResults(question, collected);
                    Completion end = answer(chat.complete(results));

                    assertSameAnswer(answer(collector.collect(streams.stream(results))), end);
                    assertThat(end.message().toolCalls()).isEmpty();
                    assertThat(end.message().content()).isNotEmpty();
                })));
    }

    private static ChatCompletionRequest withResults(ChatCompletionRequest question, Completion answer) {
        ChatCompletionRequestBuilder next = question.toBuilder().message(answer.message());
        for (ToolCall call : answer.message().toolCalls()) {
            next = next.toolResult(call, "{\"status\":\"" + ToolCallStandIns.TOOL_RESULT + "\"}");
        }
        return next.build();
    }

    /** The provider's id, its time stamp and its name for the model are not in every stream. */
    @SuppressWarnings("deprecation")
    private static void assertSameAnswer(Completion collected, Completion whole) {
        assertThat(collected.response().choices()).isEqualTo(whole.response().choices());
        assertThat(collected.response().usage()).isEqualTo(whole.response().usage());
        assertThat(collected).usingRecursiveComparison().ignoringFields("response").isEqualTo(whole);
    }

    private static Completion answer(ProviderResponse response) {
        assertThat(response).isInstanceOf(Completion.class);
        return (Completion) response;
    }
}
