package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.function.Supplier;

/**
 * A chat model that asks the test's cassette, and the application's own
 * model only while recording. The answer always goes through the
 * cassette's form, so a test that passes while recording sees the same
 * answer when it replays.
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
        ProviderResponse answer = current.session().chat(name, RecordedPrompts.request(prompt, getOptions(), false), () -> {
            try {
                return RecordedAnswers.completion(live.call(prompt));
            } catch (RuntimeException failure) {
                current.notRecorded(failure);
                throw failure;
            }
        });
        return RecordedAnswers.response(answer);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> {
            ChatModelCassettes.Tape current = tape.get();
            Flux<StreamChunk> chunks = JdkFlowAdapter.flowPublisherToFlux(
                    current.session().stream(name, RecordedPrompts.request(prompt, getOptions(), true), () -> JdkFlowAdapter.publisherToFlowPublisher(
                            live.stream(prompt).index().map(numbered -> RecordedAnswers.chunk(numbered.getT1().intValue(), numbered.getT2()))
                                    .doOnError(current::notRecorded))));
            return chunks.map(RecordedAnswers::response);
        });
    }
}
