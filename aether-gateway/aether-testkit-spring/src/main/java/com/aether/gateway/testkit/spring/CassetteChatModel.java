package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Signal;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * A chat model that asks the test's cassette, and the application's own
 * model only while recording. The answer always goes through the
 * cassette's form, masked values included, so a test that passes while
 * recording sees the same answer when it replays. The model itself is
 * asked what it would be asked without the cassette.
 */
final class CassetteChatModel implements ChatModel {

    private final String name;
    private final ChatModel live;
    private final CurrentTest<ChatModelCassettes.Tape> test;

    CassetteChatModel(String name, ChatModel live, CurrentTest<ChatModelCassettes.Tape> test) {
        this.name = name;
        this.live = live;
        this.test = test;
    }

    @Override
    public ChatOptions getOptions() {
        return live.getOptions();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ChatModelCassettes.Tape current = test.get();
        AtomicReference<ChatResponse> said = new AtomicReference<>();
        ChatResponse given = RecordedAnswers.response(current.session().chat(name, RecordedPrompts.request(prompt, getOptions(), false),
                RecordedPrompts.options(prompt, getOptions()), () -> {
                    try {
                        said.set(live.call(current.asTheModelKnowsIt(prompt)));
                        return RecordedAnswers.completion(said.get());
                    } catch (RuntimeException failure) {
                        current.notRecorded(failure);
                        throw failure;
                    }
                }));
        if (said.get() == null) {
            return given;
        }
        ChatResponse marked = LiveMessages.marked(LiveMessages.newMark(), given);
        current.liveMessages().remember(said.get(), marked);
        return marked;
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        Supplier<ChatModelCassettes.Tape> tape = test.whenRead();
        return Flux.defer(() -> {
            ChatModelCassettes.Tape current = tape.get();
            List<ChatResponse> said = new CopyOnWriteArrayList<>();
            Flux<StreamChunk> chunks = JdkFlowAdapter.flowPublisherToFlux(current.session().stream(
                    name, RecordedPrompts.request(prompt, getOptions(), true), RecordedPrompts.options(prompt, getOptions()),
                    () -> JdkFlowAdapter.publisherToFlowPublisher(live.stream(current.asTheModelKnowsIt(prompt))
                            .doOnNext(said::add)
                            .index().map(numbered -> RecordedAnswers.chunk(numbered.getT1().intValue(), numbered.getT2()))
                            .doOnError(current::notRecorded))));
            Flux<ChatResponse> answer = chunks.map(RecordedAnswers::response);
            return current.session().recording() ? remembered(said, answer, current.liveMessages()) : answer;
        });
    }

    /**
     * The recording of a stream begins when the live one has ended, so it
     * can be remembered before the application is given any of it, and
     * may stop reading.
     */
    private static Flux<ChatResponse> remembered(List<ChatResponse> said, Flux<ChatResponse> answer, LiveMessages liveMessages) {
        String mark = LiveMessages.newMark();
        return answer.map(piece -> LiveMessages.marked(mark, piece)).materialize().collectList()
                .doOnNext(signals -> liveMessages.rememberPieces(List.copyOf(said), signals.stream().filter(Signal::isOnNext).map(Signal::get).toList()))
                .flatMapMany(Flux::fromIterable)
                .dematerialize();
    }
}
