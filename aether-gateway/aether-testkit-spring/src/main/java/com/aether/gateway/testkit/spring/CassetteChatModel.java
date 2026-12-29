package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Optional;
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
    private final Supplier<ChatModelCassettes.Tape> tape;

    CassetteChatModel(String name, ChatModel live, Supplier<ChatModelCassettes.Tape> tape) {
        this.name = name;
        this.live = live;
        this.tape = tape;
    }

    @Override
    public ChatOptions getOptions() {
        return live.getOptions();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ChatModelCassettes.Tape current = tape.get();
        AtomicReference<ChatResponse> said = new AtomicReference<>();
        ChatResponse given = RecordedAnswers.response(current.session().chat(name, RecordedPrompts.request(prompt, getOptions(), false),
                RecordedPrompts.options(prompt, getOptions()), () -> {
                    try {
                        said.set(live.call(current.liveMessages().restoredIn(prompt)));
                        return RecordedAnswers.completion(said.get());
                    } catch (RuntimeException failure) {
                        current.notRecorded(failure);
                        throw failure;
                    }
                }));
        Optional.ofNullable(said.get()).ifPresent(answer -> current.liveMessages().remember(answer, given));
        return given;
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> {
            ChatModelCassettes.Tape current = tape.get();
            List<ChatResponse> said = new CopyOnWriteArrayList<>();
            List<ChatResponse> given = new CopyOnWriteArrayList<>();
            Flux<StreamChunk> chunks = JdkFlowAdapter.flowPublisherToFlux(current.session().stream(
                    name, RecordedPrompts.request(prompt, getOptions(), true), RecordedPrompts.options(prompt, getOptions()),
                    () -> JdkFlowAdapter.publisherToFlowPublisher(live.stream(current.liveMessages().restoredIn(prompt))
                            .doOnNext(said::add)
                            .index().map(numbered -> RecordedAnswers.chunk(numbered.getT1().intValue(), numbered.getT2()))
                            .doOnError(current::notRecorded))));
            Flux<ChatResponse> answer = chunks.map(RecordedAnswers::response);
            return current.session().recording()
                    ? answer.doOnNext(given::add).doOnComplete(() -> current.liveMessages().remember(said, given))
                    : answer;
        });
    }
}
