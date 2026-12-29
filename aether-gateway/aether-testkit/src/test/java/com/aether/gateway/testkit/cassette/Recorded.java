package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.Usage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** Test data: requests, answers and recorded interactions. */
final class Recorded {

    static final String SAMPLE = "sample/order-lookup";

    private Recorded() {
    }

    static ChatCompletionRequest ask(String model, String message) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", message)), false);
    }

    static ChatCompletionRequest ask(String message) {
        return ask("gpt-4o", message);
    }

    static ChatCompletionRequest askStreaming(String message) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", message)), true);
    }

    static ProviderResponse.Completion answer(String text) {
        return new ProviderResponse.Completion(new ChatCompletionResponse(
                "chatcmpl-1", "chat.completion", 1_766_700_000L, "gpt-4o-2024-08-06",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", text), "stop")),
                new Usage(9, 3, 12)));
    }

    static List<StreamChunk> chunks(String... pieces) {
        List<StreamChunk> content = IntStream.range(0, pieces.length)
                .mapToObj(index -> new StreamChunk("chatcmpl-2", index, pieces[index], false))
                .toList();
        StreamChunk last = new StreamChunk("chatcmpl-2", pieces.length, "", true, List.of(), "stop", new Usage(9, pieces.length, 9 + pieces.length));
        return java.util.stream.Stream.concat(content.stream(), java.util.stream.Stream.of(last)).toList();
    }

    static RecordedInteraction.Chat chat(String question, String reply) {
        return new RecordedInteraction.Chat("primary", ask(question), answer(reply), Duration.ZERO);
    }

    static RecordedInteraction.Chat chat(String provider, ChatCompletionRequest request, ProviderResponse response) {
        return new RecordedInteraction.Chat(provider, request, response, Duration.ZERO);
    }

    static RecordedInteraction.Stream stream(String question, String... pieces) {
        return new RecordedInteraction.Stream("primary", askStreaming(question), chunks(pieces), new StreamEnd.Completed(), List.of());
    }

    static List<StreamChunk> read(Flow.Publisher<StreamChunk> stream) {
        List<StreamChunk> chunks = new ArrayList<>();
        CompletableFuture<Void> ended = new CompletableFuture<>();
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

    static Flow.Publisher<StreamChunk> liveStream(List<StreamChunk> chunks, Throwable failure) {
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

    static String resource(String cassetteName) {
        String path = "/aether-cassettes/" + cassetteName + ".json";
        try (InputStream in = Recorded.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("no test resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
