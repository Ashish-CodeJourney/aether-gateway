package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

import java.util.List;

import static com.aether.gateway.springai.Gateways.ROUTE;
import static com.aether.gateway.springai.Gateways.chatModelOn;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AetherChatModelFailureTest {

    @Test
    void theFallbackProviderAnswersWhenThePrimaryIsDown() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Answered by the fallback");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        ChatResponse response = chatModelOn(gateway).call(new Prompt("hello"));

        assertThat(response.getResult().getOutput().getText()).isEqualTo("Answered by the fallback");
        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("fallback");
        assertThat(response.getMetadata().<List<String>>get(AetherMetadata.FAILOVER_CHAIN)).containsExactly("primary", "fallback");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }

    @Test
    void everyProviderDownIsATransientFailureNamingTheProvidersTried() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysFails(Failure.rateLimited());
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary, fallback));

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOf(TransientAiException.class)
                .isInstanceOfSatisfying(AetherTransientAiException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("no_healthy_provider");
                    assertThat(failure.httpStatus()).isEqualTo(502);
                    assertThat(failure.failoverChain()).containsExactly("primary", "fallback");
                })
                .hasMessageContaining("no_healthy_provider")
                .hasMessageContaining("All providers unavailable");
    }

    @Test
    void aRequestTheProviderRejectsIsNotTransientAndIsNotFailedOver() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.status(400).message("messages: too long"));
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("never asked");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary, fallback));

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOf(NonTransientAiException.class)
                .isInstanceOfSatisfying(AetherNonTransientAiException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("provider_error");
                    assertThat(failure.httpStatus()).isEqualTo(400);
                    assertThat(failure.error().message()).contains("messages: too long");
                });
        assertThat(fallback.callCount()).isZero();
    }

    @Test
    void aServerErrorIsTransientWhenNoOtherProviderIsLeftToAnswer() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serverError());
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOfSatisfying(AetherTransientAiException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("no_healthy_provider");
                    assertThat(failure.failoverChain()).containsExactly("primary");
                });
    }

    @Test
    void aModelNoRouteMatchesIsNotTransient() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysReplies("ok"))
                .route("support", "primary")
                .build();
        AetherChatModel model = chatModelOn(gateway, AetherChatOptions.builder().model("no-such-route").build());

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOfSatisfying(AetherNonTransientAiException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo("unknown_route"));
    }

    @Test
    void aSpentBudgetIsReportedWithTheGatewaysOwnErrorCode() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysReplies("ok"))
                .monthlyTokenBudget(1)
                .build();
        AetherChatModel model = chatModelOn(gateway);

        assertThatThrownBy(() -> model.call(new Prompt("a prompt that needs more than one token")))
                .isInstanceOf(TransientAiException.class)
                .isInstanceOfSatisfying(AetherFailure.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("budget_exceeded");
                    assertThat(failure.httpStatus()).isEqualTo(429);
                });
    }

    @Test
    void aRejectionTheGatewayCallsRetryableIsTransient() {
        ProviderResponse.ProviderError conflict =
                new ProviderResponse.ProviderError("provider_error", "try again", 409, true, 1, List.of("primary"));
        AetherChatModel model = AetherChatModel.builder()
                .chat(request -> conflict)
                .stream(request -> {
                    throw new AssertionError("a call that is not streamed must not use the streaming use case");
                })
                .defaultOptions(AetherChatOptions.builder().model(ROUTE).build())
                .build();

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOfSatisfying(AetherTransientAiException.class, failure -> assertThat(failure.error()).isSameAs(conflict));
    }

    @Test
    void anErrorThatIsNotAProviderFailureReachesTheCallerUnchanged() {
        MockLlm scriptedForSomethingElse = MockLlm.named("primary");
        scriptedForSomethingElse.when(com.aether.gateway.testkit.RequestMatchers.request().lastUserMessageContains("refund")).thenReply("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(scriptedForSomethingElse));

        assertThatThrownBy(() -> model.call(new Prompt("What is the weather?"))).isInstanceOf(UnmatchedRequestError.class);
    }
}
