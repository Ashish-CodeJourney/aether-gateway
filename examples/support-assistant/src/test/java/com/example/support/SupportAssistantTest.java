package com.example.support;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.RequestMatchers.request;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static com.example.support.Assistants.MAX_TOOL_ROUNDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The assistant on the production router with scripted providers: no Spring
 * context, no network, no key. One retry per provider, as in the starter.
 */
@AetherTest(maxRetriesPerProvider = 1)
class SupportAssistantTest {

    AetherTestGateway gateway;

    @AetherMock("primary")
    MockLlm primary;

    @AetherMock("fallback")
    MockLlm fallback;

    @Test
    void answersTheCustomerWithTheModelsReply() {
        primary.when(request().lastUserMessageContains("return policy"))
                .thenReply(Reply.text("You can return any item within 30 days.").usage(120, 15));

        SupportAnswer answer = assistant().answer("What is your return policy?");

        assertThat(answer.answer()).isEqualTo("You can return any item within 30 days.");
        assertThat(answer.provider()).isEqualTo("primary");
        assertThat(answer.llmCalls()).isEqualTo(1);
        assertThat(answer.toolsUsed()).isEmpty();
        assertThat(answer.usage()).isEqualTo(new TokenUsage(120, 15, 135));
        assertThatAether(gateway).usedProvider("primary").attempted("primary").madeNoExternalProviderCalls();
    }

    @Test
    void sendsTheSupportInstructionsAndOffersTheOrderLookupTool() {
        primary.when(request().model("support").systemPromptContains("customer support").hasTool("lookup_order"))
                .thenReply("Hello! How can I help?");

        assertThat(assistant().answer("Hi").answer()).isEqualTo("Hello! How can I help?");
    }

    @Test
    void answersFromTheFallbackWhenThePrimaryIsDown() {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("Our stores open at 9am.");

        SupportAnswer answer = assistant().answer("When do you open?");

        assertThat(answer.answer()).isEqualTo("Our stores open at 9am.");
        assertThat(answer.provider()).isEqualTo("fallback");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").attempted("primary", "primary", "fallback");
    }

    @Test
    void failsOverOnAnInternalServerErrorToo() {
        primary.alwaysFails(Failure.serverError());
        fallback.alwaysReplies("Our stores open at 9am.");

        assertThat(assistant().answer("When do you open?").provider()).isEqualTo("fallback");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback");
    }

    @Test
    void retriesARateLimitedProviderAndAnswersFromIt() {
        primary.when(anyRequest()).thenFail(Failure.rateLimited()).thenReply("Yes, we ship worldwide.");

        SupportAnswer answer = assistant().answer("Do you ship abroad?");

        assertThat(answer.answer()).isEqualTo("Yes, we ship worldwide.");
        assertThatAether(gateway).usedProvider("primary").attempted("primary", "primary");
        assertThat(fallback.callCount()).isZero();
    }

    @Test
    void looksUpTheOrderWhenTheModelAsksForIt() {
        primary.when(request().hasTool("lookup_order"))
                .thenReply(Reply.toolCall("lookup_order", "{\"orderId\":\"A-1001\"}").usage(200, 20))
                .thenReply(Reply.text("Order A-1001 has shipped with DHL and arrives on 4 January.").usage(260, 12));

        SupportAnswer answer = assistant().answer("Where is my order A-1001?");

        assertThat(answer.answer()).isEqualTo("Order A-1001 has shipped with DHL and arrives on 4 January.");
        assertThat(answer.toolsUsed()).containsExactly("lookup_order");
        assertThat(answer.llmCalls()).isEqualTo(2);
        assertThat(answer.usage()).isEqualTo(new TokenUsage(460, 32, 492));
        assertThatAether(gateway).hasCallCount(2);

        List<ChatMessage> secondRequest = primary.lastRequest().messages();
        ChatMessage toolRequest = secondRequest.get(secondRequest.size() - 2);
        ChatMessage toolResult = secondRequest.getLast();
        assertThat(toolRequest.role()).isEqualTo("assistant");
        assertThat(toolResult.role()).isEqualTo("tool");
        assertThat(toolResult.toolCallId()).isEqualTo(toolRequest.toolCalls().getFirst().id());
        assertThat(toolResult.content()).contains("\"status\":\"SHIPPED\"", "\"carrier\":\"DHL\"", "\"estimatedDelivery\":\"2027-01-04\"");
    }

    @Test
    void tellsTheModelWhenTheOrderDoesNotExist() {
        primary.when(anyRequest())
                .thenToolCall("lookup_order", "{\"orderId\":\"Z-404\"}")
                .thenReply("I could not find order Z-404.");

        assistant().answer("Where is my order Z-404?");

        assertThat(primary.lastRequest().messages().getLast().content()).contains("order_not_found", "Z-404");
    }

    @Test
    void tellsTheModelWhenItsToolArgumentsAreUnusable() {
        primary.when(anyRequest())
                .thenToolCall("lookup_order", "not json")
                .thenReply("Which order do you mean?");

        assertThat(assistant().answer("Where is my order?").answer()).isEqualTo("Which order do you mean?");
        assertThat(primary.lastRequest().messages().getLast().content()).contains("invalid_arguments");
    }

    @Test
    void stopsWhenTheModelKeepsAskingForTools() {
        primary.when(anyRequest()).thenToolCall("lookup_order", "{\"orderId\":\"A-1001\"}");

        assertThatThrownBy(() -> assistant().answer("Where is my order A-1001?"))
                .isInstanceOf(AssistantUnavailableException.class)
                .hasMessageContaining("tool");
        assertThat(primary.callCount()).isEqualTo(MAX_TOOL_ROUNDS + 1);
    }

    /**
     * The timeout takes four seconds of the virtual clock and none of the
     * real one, far inside the gateway's limits on one attempt and on the
     * whole request. A provider that timed out is not tried again: the
     * fallback is next.
     */
    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void leavesAProviderThatTimesOutForTheFallbackWithoutReallyWaiting() {
        primary.alwaysFails(Failure.timeout(Duration.ofSeconds(4)));
        fallback.alwaysReplies("Sorry for the wait. How can I help?");

        SupportAnswer answer = assistant().answer("Hello?");

        assertThat(answer.provider()).isEqualTo("fallback");
        assertThat(gateway.clock().elapsed()).isGreaterThanOrEqualTo(Duration.ofSeconds(4)).isLessThan(Duration.ofSeconds(8));
        assertThat(primary.callCount()).isEqualTo(1);
        assertThatAether(gateway).failedOverFrom("primary").to("fallback");
    }

    @Test
    void reportsTheAssistantAsUnavailableWhenEveryProviderFails() {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysFails(Failure.connectionReset());

        assertThatThrownBy(() -> assistant().answer("Anyone there?")).isInstanceOf(AssistantUnavailableException.class);
        assertThat(gateway.lastCall().succeeded()).isFalse();
        assertThat(gateway.lastCall().attemptedProviders()).contains("primary", "fallback");
    }

    @Test
    void estimatesTheCostOfTheAnswerFromThePriceList() {
        primary.alwaysReplies(Reply.text("Hi!").usage(1_000, 500));

        SupportAnswer answer = assistant().answer("Hi");

        assertThat(answer.estimatedCostUsd()).hasValueSatisfying(cost -> assertThat(cost).isEqualByComparingTo("0.002"));
    }

    /** A provider often reports a dated snapshot name; the price list is keyed by the model the route asked for. */
    @Test
    void pricesAnAnswerByTheRoutedModelNotTheNameTheProviderReports() {
        primary.alwaysReplies(Reply.text("Hi!").model("support-2026-11-20").usage(1_000, 500));

        SupportAnswer answer = assistant().answer("Hi");

        assertThat(answer.model()).isEqualTo("support");
        assertThat(answer.estimatedCostUsd()).hasValueSatisfying(cost -> assertThat(cost).isEqualByComparingTo("0.002"));
    }

    @Test
    void leavesTheCostOutWhenTheServingProviderHasNoPrice() {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies(Reply.text("Hi!").usage(1_000, 500));

        assertThat(assistant().answer("Hi").estimatedCostUsd()).isEmpty();
    }

    private SupportAssistant assistant() {
        return Assistants.assistantOn(gateway);
    }
}
