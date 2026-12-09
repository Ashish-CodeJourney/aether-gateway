package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelInjectionClassifierTest {

    private static ChatCompletionUseCase answering(String reply, List<ChatCompletionRequest> seen) {
        return request -> {
            seen.add(request);
            return new ProviderResponse.Completion(new ChatCompletionResponse("c", "chat.completion", 1, "judge",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", reply), "stop")), Usage.of(1, 1)));
        };
    }

    @Test
    void asksTheConfiguredRouteWithTheToolResultQuotedAsData() throws Exception {
        List<ChatCompletionRequest> seen = new ArrayList<>();

        boolean verdict = new ModelInjectionClassifier(answering(" injection.", seen), "judge").isInjection("page text");

        assertThat(verdict).isTrue();
        ChatCompletionRequest sent = seen.getFirst();
        assertThat(sent.model()).isEqualTo("judge");
        assertThat(sent.stream()).isFalse();
        assertThat(sent.temperature()).isEqualTo(0.0);
        assertThat(sent.messages().getFirst().role()).isEqualTo("system");
        assertThat(sent.messages().getLast().content()).contains("page text");
    }

    @Test
    void anyOtherAnswerMeansClean() throws Exception {
        assertThat(new ModelInjectionClassifier(answering("CLEAN", new ArrayList<>()), "judge").isInjection("x")).isFalse();
    }

    @Test
    void aProviderErrorIsRaisedSoTheFailModeApplies() {
        ChatCompletionUseCase failing = request -> new ProviderResponse.ProviderError("upstream_error", "down", 502, true, 1, List.of());

        assertThatThrownBy(() -> new ModelInjectionClassifier(failing, "judge").isInjection("x"))
                .isInstanceOf(IllegalStateException.class);
    }
}
