package com.aether.gateway.springai;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.cassette.CassetteMismatchError;
import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.cassette.CassetteStore;
import com.aether.gateway.testkit.cassette.RecordingEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.retry.TransientAiException;

import java.util.ArrayList;
import java.util.List;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The snippets of docs/guides/spring-ai.md that the sample application
 * does not already run, so the guide cannot describe an API that does
 * not exist or behaves differently.
 */
class GuideExamplesTest {

    @Test
    void testing() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Refunds take five days");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        ChatModel model = AetherChatModel.builder()
                .chat(gateway)
                .stream(gateway)
                .defaultOptions(AetherChatOptions.builder().model("support").build())
                .build();

        assertThat(ChatClient.create(model).prompt().user("How long do refunds take?").call().content())
                .isEqualTo("Refunds take five days");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback");
    }

    @Test
    void aModelAnswersFromACassetteOfRecordedProviderTraffic() {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession recording = CassetteSession.builder().store(store).name("support/refunds").mode(CassetteMode.RECORD)
                .environment(RecordingEnvironment.of(key -> null, key -> null)).open()) {
            AetherTestGateway live = AetherTestGateway.of(recording.provider(MockLlm.named("primary").alwaysReplies("Refunds take five days")));
            ChatClient.create(AetherChatModel.builder().chat(live).stream(live)
                    .defaultOptions(AetherChatOptions.builder().model("support").build()).build())
                    .prompt().user("How long do refunds take?").call().content();
        }

        CassetteSession session = CassetteSession.builder().store(store).name("support/refunds").open();
        AetherTestGateway gateway = AetherTestGateway.of(session.provider("primary"));
        ChatModel model = AetherChatModel.builder()
                .chat(gateway)
                .stream(gateway)
                .defaultOptions(AetherChatOptions.builder().model("support").build())
                .build();

        assertThat(ChatClient.create(model).prompt().user("How long do refunds take?").call().content())
                .isEqualTo("Refunds take five days");
        assertThatAether(gateway).madeNoExternalProviderCalls();
        session.verifyAllInteractionsUsed();
        assertThatThrownBy(() -> ChatClient.create(model).prompt().user("How long does delivery take?").call().content())
                .isInstanceOf(CassetteMismatchError.class);
    }

    @Test
    void theModelIsARoute() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("ok");
        AetherTestGateway gateway = AetherTestGateway.of(llm);
        ChatClient chat = ChatClient.create(AetherChatModel.builder().chat(gateway).stream(gateway)
                .defaultOptions(AetherChatOptions.builder().model("support").build()).build());
        String question = "How long do refunds take?";

        chat.prompt().user(question)
                .options(AetherChatOptions.builder().model("fast").maxTokens(256))
                .call().content();

        assertThat(llm.lastRequest().model()).isEqualTo("fast");
        assertThat(llm.lastRequest().options().maxTokens()).isEqualTo(256);
    }

    @Test
    void whenACallFails() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()),
                MockLlm.named("fallback").alwaysFails(Failure.serviceUnavailable()));
        ChatClient chat = ChatClient.create(AetherChatModel.builder().chat(gateway).stream(gateway)
                .defaultOptions(AetherChatOptions.builder().model("support").build()).build());
        List<String> logged = new ArrayList<>();

        assertThatThrownBy(() -> {
            try {
                chat.prompt().user("How long do refunds take?").call().content();
            } catch (TransientAiException e) {
                if (e instanceof AetherFailure failure) {
                    logged.add(failure.errorCode() + " after trying " + failure.failoverChain());
                }
                throw e;
            }
        }).isInstanceOf(TransientAiException.class);

        assertThat(logged).containsExactly("no_healthy_provider after trying [primary, fallback]");
    }
}
