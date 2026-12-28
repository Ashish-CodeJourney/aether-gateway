package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Streaming;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.ArrayList;
import java.util.List;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The classes the starter guide shows, on scripted providers: tools, streams and failures, which an echo cannot do. */
class GuideExamplesTest {

    private static MockLlm callingTheToolOnce() {
        MockLlm llm = MockLlm.named("primary").streamsAs(Streaming.byWord());
        llm.when(anyRequest())
                .thenToolCall("lookup_order", "{\"id\":\"A-1001\"}")
                .thenReply("Your order has shipped.");
        return llm;
    }

    private static void assertTheResultWentBack(MockLlm llm) {
        assertThat(llm.requests()).hasSize(2);
        ChatMessage asked = llm.lastRequest().messages().get(2);
        assertThat(asked.toolCalls()).singleElement().satisfies(call -> assertThat(llm.lastRequest().messages().getLast())
                .isEqualTo(ChatMessage.toolResult(call, "{\"status\": \"shipped\"}")));
    }

    @Test
    void aToolIsOfferedCalledAndAnswered() {
        MockLlm llm = callingTheToolOnce();
        AetherTestGateway gateway = AetherTestGateway.of(llm);

        String answer = new OrderAssistant(gateway, gateway, new Orders()).ask("Where is order A-1001?");

        assertThat(answer).isEqualTo("Your order has shipped.");
        assertTheResultWentBack(llm);
    }

    @Test
    void theSameRoundTripStreamed() {
        MockLlm llm = callingTheToolOnce();
        AetherTestGateway gateway = AetherTestGateway.of(llm);
        List<String> pieces = new ArrayList<>();

        String answer = new OrderAssistant(gateway, gateway, new Orders()).askStreamed("Where is order A-1001?", pieces::add);

        assertThat(answer).isEqualTo("Your order has shipped.");
        assertThat(pieces).containsExactly("Your ", "order ", "has ", "shipped.");
        assertTheResultWentBack(llm);
    }

    @Test
    void aModelThatKeepsAskingForToolsIsStopped() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(anyRequest()).thenToolCall("lookup_order", "{\"id\":\"A-1001\"}");
        AetherTestGateway gateway = AetherTestGateway.of(llm);

        assertThatThrownBy(() -> new OrderAssistant(gateway, gateway, new Orders()).ask("Where is order A-1001?"))
                .hasMessage("The model keeps asking for tools");
    }

    @Test
    void aFailureSaysWhatWentWrong() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysFails(Failure.status(400)));

        assertThatThrownBy(() -> new Assistant(gateway).ask("Hello")).hasMessageStartingWith("provider_error: ");
    }

    @Test
    void aStrictRequestIsServedByAProviderThatHasTheParameters() {
        MockLlm without = MockLlm.named("without").alwaysReplies("no seed").ignores(RequestParameter.SEED);
        MockLlm with = MockLlm.named("with").alwaysReplies("seeded");
        AetherTestGateway gateway = AetherTestGateway.of(without, with);

        assertThat(new StrictAssistant(gateway).sameAnswerEveryTime("Hello")).isInstanceOf(ProviderResponse.Completion.class);
        assertThatAether(gateway).usedProvider("with");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aFailedAttemptIsLogged(CapturedOutput output) {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()), MockLlm.named("fallback").alwaysReplies("Hi"));

        new WatchedAssistant(gateway).ask(ChatCompletionRequest.builder("smart").user("Hello").build());

        assertThat(output).contains("Attempt 1 on primary/smart failed_over: provider_error");
    }
}
