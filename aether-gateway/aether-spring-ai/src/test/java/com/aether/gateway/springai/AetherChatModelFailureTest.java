package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.TestQuota;
import com.aether.gateway.testkit.UnmatchedRequestError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

import java.time.Duration;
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
    void theAttemptsOfACallRetriedOnThePrimaryAndServedByTheFallbackAreEveryProviderCall() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Answered by the fallback");
        AetherTestGateway gateway = AetherTestGateway.builder().providers(primary, fallback).maxRetriesPerProvider(1).build();

        ChatResponse response = chatModelOn(gateway).call(new Prompt("hello"));

        assertThatAether(gateway).attempted("primary", "primary", "fallback");
        assertThat(response.getMetadata().<Integer>get(AetherMetadata.ATTEMPTS)).isEqualTo(3);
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

    /** A provider slower than the gateway's limit on one attempt (five minutes unless set) is cut and failed over. */
    @Test
    void aProviderThatDoesNotAnswerInTimeIsFailedOver() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("too late").after(Duration.ofMinutes(6)));
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Answered in time");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        ChatResponse response = chatModelOn(gateway).call(new Prompt("hello"));

        assertThat(response.getResult().getOutput().getText()).isEqualTo("Answered in time");
        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("fallback");
        assertThat(gateway.lastCall().attempts().get(0).errorType()).contains("provider_timeout");
    }

    @Test
    void aTimeoutWithNoProviderLeftIsATransientFailureThatSaysWhichLimitWasReached() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("too late").after(Duration.ofMinutes(6)));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOf(TransientAiException.class)
                .isInstanceOfSatisfying(AetherTransientAiException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("provider_timeout");
                    assertThat(failure.httpStatus()).isEqualTo(504);
                    assertThat(failure.failoverChain()).containsExactly("primary");
                })
                .hasMessageContaining("timeouts.response");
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
    void aSpentBudgetIsNotTransientBecauseRetryingCannotRefillIt() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysReplies("ok"))
                .monthlyTokenBudget(1)
                .build();
        AetherChatModel model = chatModelOn(gateway);

        assertThatThrownBy(() -> model.call(new Prompt("a prompt that needs more than one token")))
                .isInstanceOf(NonTransientAiException.class)
                .isInstanceOfSatisfying(AetherFailure.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("budget_exceeded");
                    assertThat(failure.httpStatus()).isEqualTo(429);
                });
    }

    @Test
    void aSpentBudgetIsNotTransientOnAStreamEither() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysReplies("ok"))
                .quota(TestQuota.rejecting("budget_exceeded"))
                .build();
        AetherChatModel model = chatModelOn(gateway);

        assertThatThrownBy(() -> model.stream(new Prompt("hello")).blockLast(Duration.ofSeconds(10)))
                .isInstanceOfSatisfying(AetherNonTransientAiException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo("budget_exceeded"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "budget_exceeded", "customer_budget_exceeded", "session_budget_exceeded", "run_budget_exceeded",
            "session_turn_limit", "run_step_limit", "tool_loop_detected"})
    void aDenialTheGatewayWillRepeatOnEveryRetryIsNotTransient(String errorCode) {
        AetherChatModel model = chatModelOn(AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysReplies("ok"))
                .quota(TestQuota.rejecting(errorCode))
                .build());

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOfSatisfying(AetherNonTransientAiException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo(errorCode);
                    assertThat(failure.httpStatus()).isEqualTo(429);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"rps_exceeded", "concurrency_exceeded", "quota_store_unavailable", "session_store_unavailable"})
    void aDenialThatLiftsByItselfStaysTransient(String errorCode) {
        AetherChatModel model = chatModelOn(AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysReplies("ok"))
                .quota(TestQuota.rejecting(errorCode))
                .build());

        assertThatThrownBy(() -> model.call(new Prompt("hello")))
                .isInstanceOfSatisfying(AetherTransientAiException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo(errorCode));
    }

    @Test
    void aProvidersOwnRateLimitStaysTransient() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.rateLimited());
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        assertThatThrownBy(() -> model.call(new Prompt("hello"))).isInstanceOf(AetherTransientAiException.class);
        assertThat(primary.callCount()).isPositive();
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
