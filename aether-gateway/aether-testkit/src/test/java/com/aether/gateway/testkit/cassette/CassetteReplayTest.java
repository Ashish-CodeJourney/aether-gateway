package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.testkit.StreamResult;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.ChatResult;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.VirtualClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Replay: a cassette answers the requests it recorded, and nothing else. */
class CassetteReplayTest {

    private static final String NAME = "refunds";

    private static <T> Supplier<T> neverLive() {
        return () -> {
            throw new AssertionError("replay must never call the provider");
        };
    }

    private static CassetteStore storeHolding(RecordedInteraction... interactions) {
        CassetteStore store = CassetteStore.inMemory();
        store.write(NAME, Cassette.of(List.of(interactions)).toJson());
        return store;
    }

    private static CassetteSession replaying(MatchRules rules, RecordedInteraction... interactions) {
        return CassetteSession.builder().store(storeHolding(interactions)).name(NAME).matching(rules).open();
    }

    private static CassetteSession replaying(RecordedInteraction... interactions) {
        return replaying(MatchRules.defaults(), interactions);
    }

    private static ChatCompletionRequest withTemperature(String message, Double temperature) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", message)), false, temperature, List.of());
    }

    @Test
    void aRecordedRequestIsAnsweredFromTheCassetteWithoutCallingTheProvider() {
        CassetteSession session = replaying(Recorded.chat("Can I get a refund?", "Refund approved"));

        ProviderResponse answer = session.chat("primary", Recorded.ask("Can I get a refund?"), neverLive());

        assertThat(answer).isEqualTo(Recorded.answer("Refund approved"));
        assertThat(session.recording()).isFalse();
    }

    @Test
    void aProviderBackedByTheCassetteNeverInvokesTheAdapterItStandsInFor() {
        List<String> liveCalls = new ArrayList<>();
        ProviderAdapter live = new ProviderAdapter() {
            @Override
            public String providerName() {
                return "openai";
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                liveCalls.add("invoke");
                return Recorded.answer("live");
            }

            @Override
            public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                liveCalls.add("invokeStreaming");
                return subscriber -> {
                };
            }
        };
        CassetteSession session = replaying(Recorded.chat("Can I get a refund?", "Refund approved"), Recorded.stream("Count", "one ", "two"));

        CassetteLlm standIn = session.provider(live);
        CassetteLlm byName = session.provider("anything");

        assertThat(standIn.providerName()).isEqualTo("openai");
        assertThat(standIn.invoke(Recorded.ask("Can I get a refund?"))).isEqualTo(Recorded.answer("Refund approved"));
        assertThat(StreamResult.of(byName.invokeStreaming(Recorded.askStreaming("Count"))).text()).isEqualTo("one two");
        assertThat(standIn.countInputTokens(Recorded.ask("Can I get a refund?"))).isEmpty();
        assertThat(standIn.batches()).isEmpty();
        assertThat(liveCalls).isEmpty();
    }

    @Test
    void aChangedRequestFailsWithADiffAgainstTheClosestRecording() {
        CassetteSession session = replaying(
                Recorded.chat("primary", withTemperature("What is the weather?", 0.2), Recorded.answer("Sunny")),
                Recorded.chat("primary", withTemperature("Can I get a refund?", null), Recorded.answer("Refund approved")));

        assertThatThrownBy(() -> session.chat("primary", withTemperature("Can I get a refund today?", 0.2), neverLive()))
                .isInstanceOf(CassetteMismatchError.class)
                .hasMessage("""
                        No recorded interaction in cassette "refunds" matches this chat request to provider "primary".

                        Closest is interaction #2, which differs in 2 fields:
                          messages[0].content
                            recorded: "Can I get a refund?"
                            received: "Can I get a refund today?"
                          temperature
                            recorded: (absent)
                            received: 0.2

                        The cassette holds 2 interactions, 0 of them replayed so far. Replay never calls a provider:
                        if the request changed on purpose, record the cassette again with -Daether.testkit.mode=record or AETHER_TESTKIT_MODE=record.""");
        assertThat(session.mismatches()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.cassette()).isEqualTo("refunds");
            assertThat(mismatch.provider()).isEqualTo("primary");
        });
    }

    @Test
    void aMismatchNeverFallsBackToAnUnrelatedAnswer() {
        CassetteSession session = replaying(Recorded.chat("Can I get a refund?", "Refund approved"));

        assertThatThrownBy(() -> session.provider("primary").invoke(Recorded.ask("Delete my account")))
                .isInstanceOf(CassetteMismatchError.class);
        assertThatThrownBy(() -> session.provider("primary").invokeStreaming(Recorded.askStreaming("Can I get a refund?")))
                .isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("matches this stream request")
                .hasMessageContaining("It holds no stream interaction at all.");
        assertThat(session.unusedInteractions()).hasSize(1);
    }

    @Test
    void identicalRequestsAreAnsweredInTheOrderTheyWereRecordedAndNotMoreOften() {
        CassetteSession session = replaying(
                Recorded.chat("Roll a die", "4"),
                Recorded.chat("What is the weather?", "Sunny"),
                Recorded.chat("Roll a die", "6"));

        assertThat(session.chat("primary", Recorded.ask("Roll a die"), neverLive())).isEqualTo(Recorded.answer("4"));
        assertThat(session.chat("primary", Recorded.ask("Roll a die"), neverLive())).isEqualTo(Recorded.answer("6"));
        assertThatThrownBy(() -> session.chat("primary", Recorded.ask("Roll a die"), neverLive()))
                .isInstanceOf(CassetteMismatchError.class)
                .hasMessage("""
                        Cassette "refunds" has no unused recording left for this chat request to provider "primary".

                        It was recorded 2 times (interactions #1, #3) and this is request number 3.

                        The cassette holds 3 interactions, 2 of them replayed so far. Replay never calls a provider:
                        if the request changed on purpose, record the cassette again with -Daether.testkit.mode=record or AETHER_TESTKIT_MODE=record.""");
    }

    @Test
    void theClosestRecordingIsTheOneWithTheFewestDifferences() {
        ChatCompletionRequest twoTurns = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("system", "Be brief."), new ChatMessage("user", "Can I get a refund?")), false);
        ChatCompletionRequest otherModel = new ChatCompletionRequest("gpt-4o-mini",
                List.of(new ChatMessage("system", "Be brief."), new ChatMessage("user", "Can I get a refund?")), false);
        CassetteSession session = replaying(
                Recorded.chat("What is the weather?", "Sunny"),
                Recorded.chat("primary", twoTurns, Recorded.answer("Refund approved")));

        assertThatThrownBy(() -> session.chat("primary", otherModel, neverLive()))
                .hasMessageContaining("""
                        Closest is interaction #2, which differs in 1 field:
                          model
                            recorded: "gpt-4o"
                            received: "gpt-4o-mini"
                        """);
        assertThatThrownBy(() -> session.chat("primary", Recorded.ask("What is the weather?").withModel("gpt-4o-mini"), neverLive()))
                .hasMessageContaining("Closest is interaction #1, which differs in 1 field:");
    }

    @Test
    void anAddedOrRemovedMessageIsReportedByItsPosition() {
        ChatCompletionRequest twoTurns = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("system", "Be brief."), new ChatMessage("user", "Can I get a refund?")), false);
        CassetteSession session = replaying(Recorded.chat("primary", twoTurns, Recorded.answer("Refund approved")));

        assertThatThrownBy(() -> session.chat("primary",
                new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("system", "Be brief.")), false), neverLive()))
                .hasMessageContaining("""
                          messages[1]
                            recorded: {"role":"user","content":"Can I get a refund?"}
                            received: (absent)
                        """);
    }

    @Test
    void aLongValueIsShownAroundTheFirstDifference() {
        String shared = "All work and no play makes Jack a dull boy. ".repeat(40);
        CassetteSession session = replaying(Recorded.chat(shared + "The end.", "ok"));

        assertThatThrownBy(() -> session.chat("primary", Recorded.ask(shared + "The END."), neverLive()))
                .hasMessageContaining("    recorded: ...")
                .hasMessageContaining("dull boy. The end.\"")
                .hasMessageContaining("dull boy. The END.\"")
                .satisfies(mismatch -> assertThat(mismatch.getMessage().lines().mapToInt(String::length).max().orElse(0)).isLessThan(260));
    }

    @Test
    void ignoredFieldsDoNotTakePartInMatching() {
        ChatCompletionRequest recorded = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("system", "Today is Monday."), new ChatMessage("user", "Can I get a refund?")), false, 0.2, List.of(),
                null, null, new GenerationOptions(100, List.of(), null, null, 7L));
        ChatCompletionRequest received = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("system", "Today is Friday."), new ChatMessage("user", "Can I get a refund?")), false, 0.9, List.of(),
                null, null, new GenerationOptions(100, List.of(), null, null, 8L));
        MatchRules lenient = MatchRules.defaults().ignoring("temperature", "seed").ignoring("messages[0].content");

        assertThat(replaying(lenient, Recorded.chat("primary", recorded, Recorded.answer("Refund approved")))
                .chat("primary", received, neverLive())).isEqualTo(Recorded.answer("Refund approved"));
        assertThatThrownBy(() -> replaying(MatchRules.defaults().ignoring("temperature"), Recorded.chat("primary", recorded, Recorded.answer("x")))
                .chat("primary", received, neverLive()))
                .hasMessageContaining("which differs in 2 fields:")
                .hasMessageContaining("  messages[0].content\n")
                .hasMessageContaining("  seed\n");
    }

    @Test
    void anIgnoredFieldCanCoverEveryElementOfAList() {
        ChatCompletionRequest recorded = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "first wording"), new ChatMessage("user", "second wording")), false);
        ChatCompletionRequest received = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "another wording"), new ChatMessage("user", "yet another")), false);

        CassetteSession session = replaying(MatchRules.defaults().ignoring("messages[*].content"),
                Recorded.chat("primary", recorded, Recorded.answer("ok")));

        assertThat(session.chat("primary", received, neverLive())).isEqualTo(Recorded.answer("ok"));
    }

    @Test
    void anIgnoredFieldMustBeARequestField() {
        assertThatThrownBy(() -> MatchRules.defaults().ignoring("temprature"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown request field \"temprature\" in ignoring(\"temprature\"). Request fields: model, messages, tools, toolChoice, "
                        + "temperature, maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, thinking, responseFormat, inputs, dimensions.");
        assertThatThrownBy(() -> MatchRules.defaults().ignoring("messages[first].content"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid field path \"messages[first].content\": write a field name, then .field, [3] or [*] for each step, "
                        + "as in messages[*].content.");
    }

    @Test
    void theProviderNameIsOnlyComparedWhenAskedFor() {
        RecordedInteraction.Chat fromOpenAi = Recorded.chat("openai", Recorded.ask("Can I get a refund?"), Recorded.answer("Refund approved"));

        assertThat(replaying(fromOpenAi).chat("anthropic", Recorded.ask("Can I get a refund?"), neverLive()))
                .isEqualTo(Recorded.answer("Refund approved"));
        assertThatThrownBy(() -> replaying(MatchRules.defaults().matchingProvider(), fromOpenAi)
                .chat("anthropic", Recorded.ask("Can I get a refund?"), neverLive()))
                .hasMessageContaining("""
                        Closest is interaction #1, which differs in 1 field:
                          provider
                            recorded: "openai"
                            received: "anthropic"
                        """);
    }

    @Test
    void toolDefinitionsAreComparedAsJsonNotAsText() {
        ChatCompletionRequest recorded = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Where is order 42?")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\",\"parameters\":{\"type\":\"object\"}}}"), "\"auto\"");
        ChatCompletionRequest reordered = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Where is order 42?")), false, null,
                List.of("{ \"function\": { \"parameters\": { \"type\": \"object\" }, \"name\": \"lookup_order\" }, \"type\": \"function\" }"), "\"auto\"");
        ChatCompletionRequest renamed = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Where is order 42?")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"find_order\",\"parameters\":{\"type\":\"object\"}}}"), "\"auto\"");
        CassetteSession session = replaying(Recorded.chat("primary", recorded, Recorded.answer("In transit")));

        assertThatThrownBy(() -> session.chat("primary", renamed, neverLive()))
                .hasMessageContaining("""
                          tools[0].function.name
                            recorded: "lookup_order"
                            received: "find_order"
                        """);
        assertThat(session.chat("primary", reordered, neverLive())).isEqualTo(Recorded.answer("In transit"));
    }

    @Test
    void aCustomMatcherDecidesWhichRecordingAnswersAChatRequest() {
        MatchRules byLastWord = MatchRules.defaults().using((recorded, received) ->
                lastWord(recorded).equals(lastWord(received)));
        CassetteSession session = replaying(byLastWord,
                Recorded.chat("Tell me about refunds", "Refunds take 5 days"),
                Recorded.chat("Tell me about shipping", "Shipping is free"));

        assertThat(session.chat("primary", Recorded.ask("gpt-4o-mini", "What about shipping"), neverLive())).isEqualTo(Recorded.answer("Shipping is free"));
        assertThatThrownBy(() -> session.chat("primary", Recorded.ask("Tell me about returns"), neverLive()))
                .hasMessageContaining("which the custom matcher rejected");
    }

    private static String lastWord(ChatCompletionRequest request) {
        String[] words = request.messages().get(request.messages().size() - 1).content().split(" ");
        return words[words.length - 1];
    }

    @Test
    void aStreamIsReplayedChunkByChunkAndEndsTheWayItDid() {
        List<StreamChunk> twoWords = List.of(new StreamChunk("c1", 0, "one ", false), new StreamChunk("c1", 1, "two ", false));
        CassetteSession session = replaying(
                Recorded.stream("complete", "one ", "two"),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("lost"), twoWords,
                        new StreamEnd.ProviderFailure(200, "provider_error", "connection lost", false), List.of()),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("refused"), List.of(),
                        new StreamEnd.ProviderFailure(503, "provider_error", "Provider primary returned HTTP 503", true), List.of()),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("garbled"), twoWords,
                        new StreamEnd.OtherFailure("tools.jackson.core.exc.StreamReadException", "Unexpected character"), List.of()),
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("cancelled"), twoWords, new StreamEnd.Cancelled(), List.of()));

        StreamResult complete = StreamResult.of(session.stream("primary", Recorded.askStreaming("complete"), neverLive()));
        StreamResult lost = StreamResult.of(session.stream("primary", Recorded.askStreaming("lost"), neverLive()));
        StreamResult refused = StreamResult.of(session.stream("primary", Recorded.askStreaming("refused"), neverLive()));
        StreamResult garbled = StreamResult.of(session.stream("primary", Recorded.askStreaming("garbled"), neverLive()));
        StreamResult cancelled = StreamResult.of(session.stream("primary", Recorded.askStreaming("cancelled"), neverLive()));

        assertThat(complete.chunks()).isEqualTo(Recorded.chunks("one ", "two"));
        assertThat(complete.completed()).isTrue();
        assertThat(lost.chunks()).isEqualTo(twoWords);
        assertThat(lost.error()).get().isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(200);
            assertThat(failure.errorCode()).isEqualTo("provider_error");
            assertThat(failure.getMessage()).isEqualTo("connection lost");
            assertThat(failure.retryable()).isFalse();
        });
        assertThat(refused.chunks()).isEmpty();
        assertThat(refused.error()).get().isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(503);
            assertThat(failure.retryable()).isTrue();
        });
        assertThat(garbled.chunks()).isEqualTo(twoWords);
        assertThat(garbled.error()).get().isInstanceOfSatisfying(ReplayedStreamException.class, failure -> {
            assertThat(failure.originalType()).isEqualTo("tools.jackson.core.exc.StreamReadException");
            assertThat(failure.getMessage()).isEqualTo("Unexpected character");
        });
        assertThat(cancelled.chunks()).isEqualTo(twoWords);
        assertThat(cancelled.completed()).isTrue();
    }

    @Test
    void aReplayedStreamDeliversOnlyWhatTheSubscriberAsksFor() {
        CassetteSession session = replaying(Recorded.stream("Count", "one ", "two ", "three"));
        List<String> received = new ArrayList<>();
        List<Flow.Subscription> subscriptions = new ArrayList<>();

        session.stream("primary", Recorded.askStreaming("Count"), neverLive()).subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscriptions.add(subscription);
            }

            @Override
            public void onNext(StreamChunk chunk) {
                received.add(chunk.deltaContent());
            }

            @Override
            public void onError(Throwable failure) {
                received.add("error");
            }

            @Override
            public void onComplete() {
                received.add("complete");
            }
        });

        assertThat(received).isEmpty();
        subscriptions.get(0).request(2);
        assertThat(received).containsExactly("one ", "two ");
        subscriptions.get(0).cancel();
        subscriptions.get(0).request(5);
        assertThat(received).containsExactly("one ", "two ");
    }

    @Test
    void embeddingsAreReplayedToo() {
        EmbeddingRequest request = new EmbeddingRequest("text-embedding-3-small", List.of("refund policy"), null);
        EmbeddingOutcome.Success vectors = new EmbeddingOutcome.Success(
                new EmbeddingResponse("text-embedding-3-small", List.of(new Embedding(0, List.of(0.25f, -0.5f))), 2));
        CassetteSession session = replaying(new RecordedInteraction.Embedding("primary", request, vectors, Duration.ZERO));

        assertThat(session.provider("primary").embed(request)).isEqualTo(vectors);
        assertThatThrownBy(() -> session.embed("primary", new EmbeddingRequest("text-embedding-3-small", List.of("shipping"), null), neverLive()))
                .isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("""
                          inputs[0]
                            recorded: "refund policy"
                            received: "shipping"
                        """);
    }

    @Test
    void interactionsTheTestDidNotUseCanBeListedAndAssertedOn() {
        CassetteSession session = replaying(
                Recorded.chat("Can I get a refund?", "Refund approved"),
                Recorded.chat("What is the weather?", "Sunny"),
                Recorded.stream("Count", "one ", "two"));

        session.chat("primary", Recorded.ask("What is the weather?"), neverLive());

        assertThat(session.interactions()).hasSize(3);
        assertThat(session.unusedInteractions()).containsExactly(
                Recorded.chat("Can I get a refund?", "Refund approved"), Recorded.stream("Count", "one ", "two"));
        assertThatThrownBy(session::verifyAllInteractionsUsed)
                .isInstanceOf(AssertionError.class)
                .hasMessage("""
                        Cassette "refunds" holds 2 interactions this test never replayed:
                          #1 chat to "primary": user "Can I get a refund?"
                          #3 stream to "primary": user "Count"
                        Record the cassette again to drop them, or remove them from the file.""");

        session.chat("primary", Recorded.ask("Can I get a refund?"), neverLive());
        StreamResult.of(session.stream("primary", Recorded.askStreaming("Count"), neverLive()));
        session.verifyAllInteractionsUsed();
    }

    @Test
    void replayWithoutACassetteFailsAndSaysHowToRecordOne() {
        CassetteStore store = CassetteStore.inMemory();

        assertThatThrownBy(() -> CassetteSession.builder().store(store).name("RefundTest/answers").open())
                .isInstanceOf(CassetteNotFoundException.class)
                .hasMessage("""
                        No cassette "RefundTest/answers" at RefundTest/answers (in memory).
                        Replay never calls a provider, so there is nothing to answer with. \
                        Record the cassette by running this test once with -Daether.testkit.mode=record or AETHER_TESTKIT_MODE=record.""");
    }

    @Test
    void replayDoesNotDependOnTheWorkingDirectoryBecauseACassetteIsAlsoFoundOnTheClasspath(@TempDir Path notTheModule) {
        Path directory = notTheModule.resolve("src/test/resources/aether-cassettes");
        CassetteStore store = CassetteStore.directory(directory);

        CassetteSession session = CassetteSession.builder().store(store).name(Recorded.SAMPLE).open();

        assertThat(session.interactions()).hasSize(4);
        assertThat(session.chat("primary", Recorded.ask("Cancel order 42"), neverLive())).isInstanceOf(ProviderResponse.ProviderError.class);
        assertThatThrownBy(() -> CassetteSession.builder().store(store).name("sample/never-recorded").open())
                .isInstanceOf(CassetteNotFoundException.class)
                .hasMessage("No cassette \"sample/never-recorded\" at " + directory.toAbsolutePath().resolve("sample/never-recorded.json")
                        + " or on the classpath as aether-cassettes/sample/never-recorded.json.\n"
                        + "Replay never calls a provider, so there is nothing to answer with. "
                        + "Record the cassette by running this test once with -Daether.testkit.mode=record or AETHER_TESTKIT_MODE=record.");
    }

    @Test
    void recordMissingReplaysACassetteThatIsOnlyOnTheClasspath(@TempDir Path notTheModule) {
        CassetteSession session = CassetteSession.builder()
                .store(CassetteStore.directory(notTheModule.resolve("src/test/resources/aether-cassettes")))
                .name(Recorded.SAMPLE)
                .mode(CassetteMode.RECORD_MISSING)
                .open();

        assertThat(session.recording()).isFalse();
        assertThat(notTheModule).isEmptyDirectory();
    }

    @Test
    void anUnreadableCassetteSaysWhichFileItIs() {
        CassetteStore store = CassetteStore.inMemory();
        store.write("broken", "{\"version\": 7, \"format\": \"aether-cassette\", \"interactions\": []}");

        assertThatThrownBy(() -> CassetteSession.builder().store(store).name("broken").open())
                .isInstanceOf(CassetteFormatException.class)
                .hasMessage("Cassette \"broken\" at broken (in memory) cannot be read. Cassette format version 7 is newer than this "
                        + "aether-testkit reads (version 2). Upgrade aether-testkit, or record the cassette again.");
    }

    @Test
    void replayLeavesTheCassetteUntouched() {
        CassetteStore store = storeHolding(Recorded.chat("Can I get a refund?", "Refund approved"));
        store.write(NAME, store.read(NAME).orElseThrow().replace("  \"version\"", "\n  \"version\""));
        String handEdited = store.read(NAME).orElseThrow();

        try (CassetteSession session = CassetteSession.builder().store(store).name(NAME).open()) {
            session.chat("primary", Recorded.ask("Can I get a refund?"), neverLive());
        }

        assertThat(store.read(NAME)).contains(handEdited);
    }

    @Test
    void replayIsInstantUnlessRecordedTimingsAreAskedFor() {
        RecordedInteraction.Chat slowChat = new RecordedInteraction.Chat("primary", Recorded.ask("a"), Recorded.answer("b"), Duration.ofMillis(800));
        RecordedInteraction.Stream slowStream = new RecordedInteraction.Stream("primary", Recorded.askStreaming("c"),
                Recorded.chunks("one ", "two"), new StreamEnd.Completed(),
                List.of(Duration.ofMillis(300), Duration.ofMillis(20), Duration.ofMillis(5)));
        VirtualClock clock = new VirtualClock();
        CassetteSession timed = CassetteSession.builder().store(storeHolding(slowChat, slowStream)).name(NAME).replayTimings(clock).open();
        CassetteSession instant = replaying(slowChat, slowStream);

        timed.chat("primary", Recorded.ask("a"), neverLive());
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(800));
        StreamResult.of(timed.stream("primary", Recorded.askStreaming("c"), neverLive()));
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(1125));

        assertThat(instant.chat("primary", Recorded.ask("a"), neverLive())).isEqualTo(Recorded.answer("b"));
        assertThat(StreamResult.of(instant.stream("primary", Recorded.askStreaming("c"), neverLive())).text()).isEqualTo("one two");
    }

    /**
     * The gateway's limit on one attempt holds for a replayed
     * call as well, on the clock its recorded time is spent on. Replayed
     * without timings the same call is instant, so no limit is reached.
     */
    @Test
    void aReplayedCallSlowerThanTheGatewaysLimitIsATimeoutOnlyWhenItsTimingsAreReplayed() {
        RecordedInteraction.Chat slow = new RecordedInteraction.Chat("primary", Recorded.ask("a"), Recorded.answer("too late"), Duration.ofMinutes(6));
        VirtualClock clock = new VirtualClock();
        CassetteSession timed = CassetteSession.builder().store(storeHolding(slow)).name(NAME).replayTimings(clock).open();
        AetherTestGateway onTheRecordedClock = AetherTestGateway.builder().clock(clock)
                .providers(timed.provider("primary"), MockLlm.named("fallback").alwaysReplies("in time")).build();
        AetherTestGateway instant = AetherTestGateway.of(replaying(slow).provider("primary"), MockLlm.named("fallback").alwaysReplies("in time"));

        ChatResult cut = onTheRecordedClock.chat("gpt-4o", "a");
        ChatResult served = instant.chat("gpt-4o", "a");

        assertThat(cut.servedBy()).contains("fallback");
        assertThat(onTheRecordedClock.lastCall().attempts().get(0).errorType()).contains("provider_timeout");
        assertThat(served.servedBy()).contains("primary");
        assertThat(served.text()).isEqualTo("too late");
    }
}
