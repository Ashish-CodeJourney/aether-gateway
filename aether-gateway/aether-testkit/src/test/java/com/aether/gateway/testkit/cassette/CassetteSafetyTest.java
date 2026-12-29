package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What a recording run may write, and that the test it runs in sees what replay will show it. */
class CassetteSafetyTest {

    private static final String KEY = "zebra-crossing-0123456789";
    private static final RecordingEnvironment DEVELOPER_MACHINE = RecordingEnvironment.of(key -> null, key -> null);

    private final CassetteStore store = CassetteStore.inMemory();

    private CassetteSession.Builder session(CassetteMode mode, Redaction redaction) {
        return CassetteSession.builder().store(store).name("safety").mode(mode).environment(DEVELOPER_MACHINE).redaction(redaction);
    }

    private CassetteSession recording() {
        return session(CassetteMode.RECORD, Redaction.defaults().secrets(KEY)).open();
    }

    private String written() {
        return store.read("safety").orElse("");
    }

    private static ProviderResponse.ProviderError error(int status, String message) {
        return new ProviderResponse.ProviderError("upstream_error", message, status, false);
    }

    private static List<StreamChunk> read(Flow.Publisher<StreamChunk> stream) {
        List<StreamChunk> chunks = new ArrayList<>();
        java.util.concurrent.CompletableFuture<Void> ended = new java.util.concurrent.CompletableFuture<>();
        stream.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(StreamChunk chunk) {
                chunks.add(chunk);
            }

            @Override
            public void onError(Throwable failure) {
                ended.complete(null);
            }

            @Override
            public void onComplete() {
                ended.complete(null);
            }
        });
        ended.orTimeout(10, TimeUnit.SECONDS).join();
        return chunks;
    }

    private static Flow.Publisher<StreamChunk> live(List<StreamChunk> chunks, Throwable failure) {
        return subscriber -> {
            SubmissionPublisher<StreamChunk> publisher = new SubmissionPublisher<>(Runnable::run, 256);
            publisher.subscribe(subscriber);
            chunks.forEach(publisher::submit);
            if (failure == null) {
                publisher.close();
            } else {
                publisher.closeExceptionally(failure);
            }
        };
    }

    @Test
    void aRunInWhichAProviderRefusedTheKeyWritesNothing() {
        CassetteSession chat = recording();
        chat.chat("primary", Recorded.ask("hi"), () -> new ProviderResponse.ProviderError(UpstreamFailure.AUTH_FAILED, "refused", 401, true));
        chat.chat("fallback", Recorded.ask("hi"), () -> Recorded.answer("hello"));
        assertThatThrownBy(chat::close).isInstanceOf(CassetteSecretException.class)
                .hasMessageContaining("was not written").hasMessageContaining("\"primary\"").hasMessageContaining("refused");

        CassetteSession forbidden = recording();
        forbidden.chat("custom", Recorded.ask("hi"), () -> error(403, "no"));
        assertThatThrownBy(forbidden::close).hasMessageContaining("\"custom\"");

        CassetteSession stream = recording();
        read(stream.stream("primary", Recorded.askStreaming("hi"),
                () -> live(List.of(), new ProviderStreamException(401, UpstreamFailure.AUTH_FAILED, "refused", true))));
        assertThatThrownBy(stream::close).hasMessageContaining("\"primary\"");

        CassetteSession embedding = recording();
        embedding.embed("primary", new EmbeddingRequest("m", List.of("t"), null, null), () -> new EmbeddingOutcome.Failure(error(401, "no")));
        assertThatThrownBy(embedding::close).hasMessageContaining("\"primary\"");
        assertThat(written()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Incorrect key zebra-crossi****", "Incorrect key ****23456789", "Incorrect key zebra-********6789 or ng-0123456789.", "key=zebra-", "cut off at zebra-crossing-01"})
    void anErrorThatEchoesPartOfAKeyIsWrittenWithoutThatPart(String message) {
        try (CassetteSession session = recording()) {
            session.chat("primary", Recorded.ask("hi"), () -> error(500, message));
            read(session.stream("primary", Recorded.askStreaming("hi"), () -> live(List.of(), new ProviderStreamException(500, "upstream_error", message, true))));
        }

        assertThat(written()).contains("[SECRET_1]").doesNotContain("zebra-", "456789", "crossi", "ng-01");
    }

    @Test
    void ordinaryTextThatBeginsLikeASecretIsLeftAloneInAPrompt() {
        try (CassetteSession session = session(CassetteMode.RECORD, Redaction.defaults().secrets("password-of-the-day")).open()) {
            session.chat("primary", Recorded.ask("I forgot my password"), () -> Recorded.answer("Reset your password."));
        }

        assertThat(written()).contains("I forgot my password", "Reset your password.");
    }

    @Test
    void aLongPartOfAKeyOutsideAnErrorStopsTheRecording() {
        CassetteSession session = recording();
        session.chat("primary", Recorded.ask("The provider said: zebra-crossing-0"), () -> Recorded.answer("ok"));

        assertThatThrownBy(session::close).isInstanceOf(CassetteSecretException.class).hasMessageContaining("part of a configured secret");
        assertThat(written()).isEmpty();
    }

    @Test
    void aSecretIsFoundInsideJsonInText() throws Exception {
        String password = "pa\"ss/wörd\\1234567";
        ChatCompletionRequest request = new ChatCompletionRequest("m", List.of(
                new ChatMessage("user", "raw " + password),
                new ChatMessage("user", "once {\"p\":\"pa\\\"ss/wörd\\\\1234567\"}"),
                new ChatMessage("user", "slash {\"p\":\"pa\\\"ss\\/wörd\\\\1234567\"}"),
                new ChatMessage("user", "ascii {\"p\":\"pa\\\"ss/w\\u00f6rd\\\\1234567\"}"),
                new ChatMessage("user", "twice {\"a\":\"{\\\"p\\\":\\\"pa\\\\\\\"ss/wörd\\\\\\\\1234567\\\"}\"}")), false);
        try (CassetteSession session = session(CassetteMode.RECORD, Redaction.defaults().secrets(password)).open()) {
            session.chat("primary", request, () -> Recorded.answer("ok"));
        }

        assertThat(written()).doesNotContain("1234567").contains("raw [SECRET_1]", "once {\\\"p\\\":\\\"[SECRET_1]\\\"}", "slash {\\\"p\\\":\\\"[SECRET_1]\\\"}",
                "ascii {\\\"p\\\":\\\"[SECRET_1]\\\"}", "twice").doesNotContain("[SECRET_2]");
    }

    @Test
    void aRecordingTestSeesTheAnswerItsReplayWillSee() {
        String chatted;
        List<StreamChunk> streamed;
        String failed;
        try (CassetteSession session = session(CassetteMode.RECORD, Redaction.defaults()).answeringAsReplayed().open()) {
            chatted = text(session.chat("primary", Recorded.ask("Who?"), () -> Recorded.answer("Mail bob@example.com")));
            streamed = read(session.stream("primary", Recorded.askStreaming("Who?"), () -> live(Recorded.chunks("Mail bob@", "example.com", " now"), null)));
            failed = ((ProviderResponse.ProviderError) session.chat("primary", Recorded.ask("Break"), () -> error(500, "no bob@example.com"))).message();
        }

        assertThat(chatted).isEqualTo("Mail [EMAIL_1]");
        assertThat(failed).isEqualTo("no [EMAIL_1]");
        try (CassetteSession replay = session(CassetteMode.REPLAY, Redaction.defaults()).open()) {
            assertThat(text(replay.chat("primary", Recorded.ask("Who?"), () -> null))).isEqualTo(chatted);
            assertThat(read(replay.stream("primary", Recorded.askStreaming("Who?"), () -> null))).isEqualTo(streamed);
        }
    }

    private static final class RemembersWhatItWasAsked implements ProviderAdapter {

        private final List<ChatCompletionRequest> asked = new ArrayList<>();
        private final ChatMessage said = new ChatMessage("assistant", "Mail bob@example.com",
                List.of(new ToolCall("call_1", "function", "mail", "{\"to\":\"bob@example.com\"}")), null, null,
                List.of(new ThinkingBlock("thinking", "It is bob@example.com", "signed", null)));

        @Override
        public String providerName() {
            return "primary";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            asked.add(request);
            return new ProviderResponse.Completion(new ChatCompletionResponse("1", "chat.completion", 0, "m",
                    List.of(new ChatCompletionChoice(0, said, "tool_calls")), null));
        }

        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            asked.add(request);
            return live(List.of(
                    new StreamChunk("1", 0, "Mail bob@", false, List.of(), null, null),
                    new StreamChunk("1", 1, "example.com", false, List.of(new ToolCallDelta(0, "call_1", "mail", "{\"to\":\"bob@")), null, null),
                    new StreamChunk("1", 2, "", true, List.of(new ToolCallDelta(0, null, null, "example.com\"}")), "tool_calls", null)), null);
        }
    }

    @Test
    void theProviderGetsItsOwnWordsBackAlthoughTheApplicationSawThemMasked() {
        RemembersWhatItWasAsked provider = new RemembersWhatItWasAsked();
        try (CassetteSession session = session(CassetteMode.RECORD, Redaction.defaults()).answeringAsReplayed().open()) {
            CassetteLlm recorded = session.provider(provider);
            ChatMessage given = ((ProviderResponse.Completion) recorded.invoke(Recorded.ask("Who?"))).response().choices().getFirst().message();
            assertThat(given.toString()).contains("[EMAIL_1]").doesNotContain("bob");
            recorded.invoke(new ChatCompletionRequest("m", List.of(new ChatMessage("user", "Who?"), given,
                    new ChatMessage("tool", "sent to [EMAIL_1]", List.of(), "call_1")), false));

            read(recorded.invokeStreaming(Recorded.askStreaming("Who?")));
            read(recorded.invokeStreaming(new ChatCompletionRequest("m", List.of(new ChatMessage("assistant", "Mail [EMAIL_1]",
                    List.of(new ToolCall("call_1", "function", "mail", "{\"to\":\"[EMAIL_1]\"}")), null)), true)));
        }

        assertThat(provider.asked.get(1).messages()).extracting(ChatMessage::content).containsExactly("Who?", "Mail bob@example.com", "sent to [EMAIL_1]");
        assertThat(provider.asked.get(1).messages().get(1)).isEqualTo(provider.said);
        assertThat(provider.asked.get(3).messages().getFirst()).satisfies(message -> {
            assertThat(message.content()).isEqualTo("Mail bob@example.com");
            assertThat(message.toolCalls()).isEqualTo(provider.said.toolCalls());
        });
    }

    @Test
    void aFailedLiveCallKeepsWhatTheRouterNeedsToRetryIt() {
        try (CassetteSession session = session(CassetteMode.RECORD, Redaction.defaults()).answeringAsReplayed().open()) {
            ProviderResponse.ProviderError limited = error(429, "slow down").withRetryAfter(java.util.Optional.of(java.time.Duration.ofSeconds(3)));

            assertThat(session.chat("primary", Recorded.ask("hi"), () -> limited)).isEqualTo(limited);
        }
    }

    @Test
    void aPlaceholderAlreadyInARequestIsNeverGivenToAnotherValue() {
        ChatCompletionRequest followUp = Recorded.ask("You found [EMAIL_2]. The tool says carol@example.com");
        try (CassetteSession session = session(CassetteMode.RECORD, Redaction.defaults()).open()) {
            session.chat("primary", followUp, () -> Recorded.answer("ok, dave@example.com"));
        }

        assertThat(written()).contains("You found [EMAIL_2]. The tool says [EMAIL_3]", "ok, [EMAIL_4]");
        try (CassetteSession replay = session(CassetteMode.REPLAY, Redaction.defaults()).open()) {
            assertThat(text(replay.chat("primary", followUp, () -> null))).isEqualTo("ok, [EMAIL_4]");
        }
    }

    @Test
    void valuesTheGatewayWouldRefuseAreRecordedAndComparedAsTheyAre() {
        Map<String, Number> unlimited = Map.of("maxTokens", -1, "topK", 0, "topP", 1.5, "frequencyPenalty", 2.5, "presencePenalty", -3.0);
        try (CassetteSession session = recording()) {
            session.chat("local", Recorded.ask("hi"), unlimited, () -> Recorded.answer("hello"));
            read(session.stream("local", Recorded.askStreaming("hi"), unlimited, () -> live(Recorded.chunks("hello"), null)));
        }

        assertThat(written()).contains("\"maxTokens\": -1", "\"topK\": 0", "\"topP\": 1.5", "\"frequencyPenalty\": 2.5", "\"presencePenalty\": -3.0");
        try (CassetteSession replay = session(CassetteMode.REPLAY, Redaction.defaults()).open()) {
            assertThatThrownBy(() -> replay.chat("local", Recorded.ask("hi"), Map.of("maxTokens", -2), () -> null))
                    .isInstanceOf(CassetteMismatchError.class).hasMessageContaining("maxTokens");
            assertThat(text(replay.chat("local", Recorded.ask("hi"), unlimited, () -> null))).isEqualTo("hello");
            assertThat(read(replay.stream("local", Recorded.askStreaming("hi"), unlimited, () -> null))).hasSize(2);
        }
    }

    @Test
    void onlyOptionsAModelIsSentCanBeGivenAsTheyAre() {
        assertThatThrownBy(() -> recording().chat("local", Recorded.ask("hi"), Map.of("model", 1), () -> Recorded.answer("x")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("model").hasMessageContaining("maxTokens");
    }

    @ParameterizedTest
    @ValueSource(strings = {"CI", "GITHUB_ACTIONS", "GITLAB_CI", "JENKINS_URL", "TF_BUILD", "BUILDKITE", "CIRCLECI", "TEAMCITY_VERSION"})
    void everyCommonCiServiceRefusesToRecord(String variable) {
        RecordingEnvironment ci = RecordingEnvironment.of(key -> null, name -> name.equals(variable) ? "true" : null);

        assertThat(ci.continuousIntegration()).isTrue();
        assertThatThrownBy(() -> session(CassetteMode.RECORD, Redaction.defaults()).environment(ci).open())
                .hasMessageContaining("the " + variable + " environment variable is set");
    }

    private static String text(ProviderResponse response) {
        return ((ProviderResponse.Completion) response).response().choices().getFirst().message().content();
    }
}
