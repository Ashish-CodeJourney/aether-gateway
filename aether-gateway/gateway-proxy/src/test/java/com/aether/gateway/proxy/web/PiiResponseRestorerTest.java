package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.pii.PiiVault;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PiiResponseRestorerTest {

    private static final PiiVault VAULT = new PiiVault(Map.of("[EMAIL_1]", "a@b.io", "[SECRET_1]", "x\"y"));

    private static List<StreamChunk> restored(PiiVault vault, StreamChunk... chunks) {
        return PiiResponseRestorer.restore(Flux.just(chunks), vault).collectList().block();
    }

    @Test
    void restoresMessageContentAndToolCallArgumentsInAResponse() {
        var dto = new ChatCompletionResponseDto("id", "chat.completion", 1, "m", List.of(
                new ChoiceDto(0, new ChatMessageDto("assistant", "hi [EMAIL_1]"), "stop"),
                new ChoiceDto(1, new ChatMessageDto("assistant", null,
                        List.of(new ToolCallDto(null, "c1", "function", new FunctionCallDto("send", "{\"k\":\"[SECRET_1]\"}"))), null),
                        "tool_calls")),
                new UsageDto(1, 2, 3));

        ChatCompletionResponseDto out = PiiResponseRestorer.restore(dto, VAULT);

        assertThat(out.choices().get(0).message().content()).isEqualTo("hi a@b.io");
        assertThat(out.choices().get(1).message().content()).isNull();
        assertThat(out.choices().get(1).message().toolCalls().getFirst().function().arguments()).isEqualTo("{\"k\":\"x\\\"y\"}");
        assertThat(out.choices().get(1).message().toolCalls().getFirst().function().name()).isEqualTo("send");
        assertThat(out.id()).isEqualTo("id");
        assertThat(out.usage()).isEqualTo(dto.usage());
        assertThat(out.choices().get(1).finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void returnsTheSameResponseWhenTheVaultIsEmpty() {
        var dto = new ChatCompletionResponseDto("id", "chat.completion", 1, "m",
                List.of(new ChoiceDto(0, new ChatMessageDto("assistant", "[EMAIL_1]"), "stop")), null);

        assertThat(PiiResponseRestorer.restore(dto, PiiVault.EMPTY)).isSameAs(dto);
    }

    @Test
    void restoresAPlaceholderSplitAcrossStreamChunksKeepingChunkMetadata() {
        var usage = new Usage(3, 4, 7);

        List<StreamChunk> out = restored(VAULT,
                new StreamChunk("s", 0, "to [EMA", false),
                new StreamChunk("s", 1, "IL_1", false),
                new StreamChunk("s", 2, "] ok", false, List.of(), null),
                new StreamChunk("s", 3, "", true, List.of(), "stop", usage));

        assertThat(out).extracting(StreamChunk::deltaContent).containsExactly("to ", "", "a@b.io ok", "");
        assertThat(out.getLast().usage()).isEqualTo(usage);
        assertThat(out.getLast().finishReason()).isEqualTo("stop");
        assertThat(out).extracting(StreamChunk::index).containsExactly(0, 1, 2, 3);
    }

    @Test
    void flushesHeldTextIntoTheLastChunk() {
        List<StreamChunk> out = restored(VAULT, new StreamChunk("s", 0, "end [EMAIL_", false), new StreamChunk("s", 1, "", true));

        assertThat(out).extracting(StreamChunk::deltaContent).containsExactly("end ", "[EMAIL_");
    }

    @Test
    void emitsATrailingChunkWhenTheStreamEndsWithoutALastFlag() {
        List<StreamChunk> out = restored(VAULT, new StreamChunk("s", 0, "x [EMAIL_1", false));

        assertThat(out).extracting(StreamChunk::deltaContent).containsExactly("x ", "[EMAIL_1");
        assertThat(out.getLast().id()).isEqualTo("s");
    }

    @Test
    void keepsToolCallDeltasOnTheirChunk() {
        var delta = new ToolCallDelta(0, "c1", "send", "{}");

        List<StreamChunk> out = restored(VAULT, new StreamChunk("s", 0, "", false, List.of(delta), null), new StreamChunk("s", 1, "", true));

        assertThat(out.getFirst().toolCallDeltas()).containsExactly(delta);
    }

    @Test
    void passesChunksThroughUntouchedWithAnEmptyVault() {
        var chunk = new StreamChunk("s", 0, "[EMA", false);

        assertThat(restored(PiiVault.EMPTY, chunk)).containsExactly(chunk);
    }
}
