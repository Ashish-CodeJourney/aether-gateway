package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.starter.WholeAnswerThenMore.Afterwards;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A provider that has sent its whole answer has answered, whatever its
 * connection does next. The router's limit on silence is left at its two
 * minutes, so an answer that waited for it would not be here in time.
 */
class WholeAnswerForEveryProviderTypeTest {

    private static final long FAR_LESS_THAN_THE_LIMIT_ON_SILENCE = 40;

    @TempDir
    Path dir;

    @ParameterizedTest
    @EnumSource(Afterwards.class)
    void aWholeAnswerIsReturnedAtOnceWhateverFollowsIt(Afterwards afterwards) throws Exception {
        EveryProviderType.withStarter(dir, new WholeAnswerThenMore(afterwards), (chat, streams, costs) -> {
            SoftAssertions everyProvider = new SoftAssertions();
            EveryProviderType.names().stream().filter(provider -> !"echo".equals(provider)).forEach(provider ->
                    List.of(StreamCollector.ignoringText(), StreamCollector.ignoringText().within(Duration.ofMinutes(5))).forEach(collector -> {
                        everyProvider.assertThatCode(() -> assertWhole(CompletableFuture.supplyAsync(
                                () -> collector.collect(ask(streams, provider)), Thread::startVirtualThread))).as(provider + ", waiting").doesNotThrowAnyException();
                        everyProvider.assertThatCode(() -> assertWhole(collector.collectAsync(ask(streams, provider))))
                                .as(provider + ", not waiting").doesNotThrowAnyException();
                    }));
            everyProvider.assertAll();
        });
    }

    private static Flow.Publisher<ProviderResponse.StreamChunk> ask(ChatStreamUseCase streams, String provider) {
        return streams.stream(ChatCompletionRequest.builder(EveryProviderType.routeTo(provider)).user("Where is order 42?").streamed().build());
    }

    private static void assertWhole(CompletableFuture<ProviderResponse> collected) throws Exception {
        assertThat(collected.get(FAR_LESS_THAN_THE_LIMIT_ON_SILENCE, TimeUnit.SECONDS)).isInstanceOfSatisfying(Completion.class, answer -> {
            assertThat(answer.message().content()).isEqualTo(EndingStandIns.TEXT);
            assertThat(answer.response().choices().getFirst().finishReason()).isEqualTo("length");
            assertThat(answer.response().usage()).isEqualTo(Usage.of(1_000, 500));
        });
    }
}
