package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionRequestBuilder;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.starter.EndingStandIns.Ending;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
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

    @TestFactory
    Stream<DynamicTest> aCollectedStreamEndsAsTheCallDoesWithoutStreaming() {
        return providersThatCallOut().flatMap(provider -> Stream.of(Ending.values())
                .filter(ending -> ending != Ending.CUT_SHORT && ending != Ending.ERROR_IN_THE_STREAM)
                .filter(ending -> !(ending == Ending.CONTENT_FILTER && "ollama".equals(provider)))
                .map(ending -> DynamicTest.dynamicTest(provider + ": " + ending, () -> {
                    ProviderResponse whole = answeredBy(provider, ending, (chat, streams, question) -> chat.complete(question));
                    ProviderResponse collected = collectedFrom(provider, ending);

                    if (ending == Ending.TOKEN_LIMIT) {
                        assertThat(answer(whole).response().choices().getFirst().finishReason()).isEqualTo("length");
                        assertSameAnswer(answer(collected), answer(whole));
                    } else {
                        assertSameError(error(collected), error(whole), ending);
                    }
                })));
    }

    /** Converse has no JSON format. */
    @TestFactory
    Stream<DynamicTest> aJsonAnswerCutByTheTokenLimitSaysSoStreamedOrNot() {
        return providersThatCallOut().filter(provider -> !"bedrock-converse".equals(provider)).map(provider -> DynamicTest.dynamicTest(provider, () -> {
            Completion whole = answer(answeredBy(provider, Ending.TOKEN_LIMIT, (chat, streams, question) -> chat.complete(asJson(question))));
            Completion collected = answer(answeredBy(provider, Ending.TOKEN_LIMIT, (chat, streams, question) -> StreamCollector.ignoringText()
                    .within(Duration.ofSeconds(20)).collect(streams.stream(asJson(question).toBuilder().streamed().build()))));

            assertThat(whole.message().content()).contains(EndingStandIns.TEXT);
            assertThat(whole.response().choices().getFirst().finishReason()).isEqualTo("length");
            assertSameAnswer(collected, whole);
        }));
    }

    private static ChatCompletionRequest asJson(ChatCompletionRequest question) {
        return question.toBuilder().responseFormat(new ResponseFormat.JsonObject()).build();
    }

    @TestFactory
    Stream<DynamicTest> aStreamThatFailsAfterItsTextIsAnErrorThatNamesItsProvider() {
        return providersThatCallOut().map(provider -> DynamicTest.dynamicTest(provider, () -> {
            ProviderError cutShort = error(collectedFrom(provider, Ending.CUT_SHORT));
            ProviderError broken = error(collectedFrom(provider, Ending.ERROR_IN_THE_STREAM));

            assertThat(cutShort.errorCode()).isEqualTo("provider_connection_lost");
            assertThat(broken.errorCode()).isEqualTo("provider_error");
            assertThat(broken.message()).endsWith("it broke");
            assertThat(List.of(cutShort, broken)).extracting(ProviderError::endedBy)
                    .containsOnly(Optional.of(new EndedBy(provider, EveryProviderType.MODEL)));
        }));
    }

    private static Stream<String> providersThatCallOut() {
        return EveryProviderType.names().stream().filter(provider -> !"echo".equals(provider));
    }

    private interface Call {
        ProviderResponse with(ChatCompletionUseCase chat, ChatStreamUseCase streams, ChatCompletionRequest question);
    }

    /** In an application of its own, so that no failure of one call is held against the provider in the next. */
    private ProviderResponse answeredBy(String provider, Ending ending, Call call) throws IOException {
        AtomicReference<ProviderResponse> response = new AtomicReference<>();
        EveryProviderType.withStarter(dir, new EndingStandIns(ending), (chat, streams, costs) -> response.set(
                call.with(chat, streams, ChatCompletionRequest.builder(EveryProviderType.routeTo(provider)).user("Where is order 42?").build())));
        return response.get();
    }

    private ProviderResponse collectedFrom(String provider, Ending ending) throws IOException {
        StringBuilder shown = new StringBuilder();
        ProviderResponse collected = answeredBy(provider, ending, (chat, streams, question) -> StreamCollector.onText(shown::append)
                .within(Duration.ofSeconds(20)).collect(streams.stream(question.toBuilder().streamed().build())));
        boolean refused = ending == Ending.TOO_MANY_REQUESTS || ending == Ending.KEY_REFUSED;
        assertThat(shown).hasToString(refused ? "" : EndingStandIns.TEXT);
        return collected;
    }

    /** The wait is what is left of it when the call returns. */
    private static void assertSameError(ProviderError collected, ProviderError whole, Ending ending) {
        assertThat(collected).usingRecursiveComparison().ignoringFields("retryAfter").isEqualTo(whole);
        assertThat(collected.endedBy()).isPresent();
        if (ending == Ending.TOO_MANY_REQUESTS) {
            assertThat(List.of(collected, whole)).allSatisfy(error -> assertThat(error.retryAfter()).hasValueSatisfying(
                    wait -> assertThat(wait).isBetween(Duration.ofSeconds(60), Duration.ofSeconds(77))));
        } else {
            assertThat(collected.retryAfter()).isEqualTo(whole.retryAfter());
        }
        if (ending == Ending.CONTENT_FILTER) {
            assertThat(collected.errorCode()).isEqualTo("content_filtered");
            assertThat(collected.usage()).isPresent();
        }
    }

    private static ProviderError error(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderError.class);
        return (ProviderError) response;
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
