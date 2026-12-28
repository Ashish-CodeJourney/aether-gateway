package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static com.aether.gateway.springai.Gateways.ROUTE;
import static com.aether.gateway.springai.Gateways.chatModelOn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AetherChatModelCallTest {

    @Test
    void answersAPromptWithTheTextTheProviderReturned() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("Refund approved");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        String answer = model.call("Can I get a refund?");

        assertThat(answer).isEqualTo("Refund approved");
        assertThat(primary.lastRequest().model()).isEqualTo(ROUTE);
        assertThat(primary.lastRequest().stream()).isFalse();
        assertThat(primary.lastRequest().messages()).containsExactly(new ChatMessage("user", "Can I get a refund?"));
    }

    @Test
    void sendsSystemUserAssistantAndToolResultMessagesInOrder() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("Order 42 has shipped");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        AssistantMessage askedForTools = AssistantMessage.builder()
                .content("Let me check")
                .toolCalls(List.of(
                        new AssistantMessage.ToolCall("call_1", "function", "lookup_order", "{\"id\":42}"),
                        new AssistantMessage.ToolCall("call_2", "function", "lookup_customer", "{\"id\":7}")))
                .build();
        ToolResponseMessage toolResults = ToolResponseMessage.builder()
                .responses(List.of(
                        new ToolResponseMessage.ToolResponse("call_1", "lookup_order", "{\"status\":\"shipped\"}"),
                        new ToolResponseMessage.ToolResponse("call_2", "lookup_customer", "{\"name\":\"Ada\"}")))
                .build();

        model.call(new Prompt(List.of(
                new SystemMessage("You are a support agent"), new UserMessage("Where is order 42?"), askedForTools, toolResults)));

        assertThat(primary.lastRequest().messages()).containsExactly(
                new ChatMessage("system", "You are a support agent"),
                new ChatMessage("user", "Where is order 42?"),
                new ChatMessage("assistant", "Let me check", List.of(
                        new ToolCall("call_1", "function", "lookup_order", "{\"id\":42}"),
                        new ToolCall("call_2", "function", "lookup_customer", "{\"id\":7}")), null),
                new ChatMessage("tool", "{\"status\":\"shipped\"}", List.of(), "call_1"),
                new ChatMessage("tool", "{\"name\":\"Ada\"}", List.of(), "call_2"));
    }

    @Test
    void anAssistantTurnThatOnlyCallsToolsIsSentWithEmptyText() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("done");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        AssistantMessage onlyTools = AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall("call_1", "function", "lookup_order", "{}")))
                .build();
        ToolResponseMessage result = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("call_1", "lookup_order", "shipped")))
                .build();

        model.call(new Prompt(List.of(new UserMessage("Where is it?"), onlyTools, result)));

        assertThat(primary.lastRequest().messages().get(1).content()).isEmpty();
    }

    @Test
    void sendsTheSamplingOptionsOfThePromptToTheProvider() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        AetherChatOptions options = AetherChatOptions.builder()
                .model("smart")
                .temperature(0.2)
                .topP(0.9)
                .topK(40)
                .maxTokens(256)
                .stopSequences(List.of("END", "STOP"))
                .seed(7L)
                .build();

        model.call(new Prompt("hello", options));

        ChatCompletionRequest received = primary.lastRequest();
        assertThat(received.model()).isEqualTo("smart");
        assertThat(received.temperature()).isEqualTo(0.2);
        assertThat(received.options()).isEqualTo(new GenerationOptions(256, List.of("END", "STOP"), 0.9, 40, 7L));
    }

    @Test
    void aPromptWithoutOptionsUsesTheModelsDefaults() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary),
                AetherChatOptions.builder().model("cheap").temperature(0.7).maxTokens(100).build());

        model.call(new Prompt("hello"));

        assertThat(primary.lastRequest().model()).isEqualTo("cheap");
        assertThat(primary.lastRequest().temperature()).isEqualTo(0.7);
        assertThat(primary.lastRequest().options().maxTokens()).isEqualTo(100);
    }

    @Test
    void aPromptWithNoOptionsSetSendsNoneToTheProvider() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        model.call(new Prompt("hello"));

        assertThat(primary.lastRequest().temperature()).isNull();
        assertThat(primary.lastRequest().options()).isEqualTo(GenerationOptions.NONE);
    }

    @Test
    void portableChatOptionsAreLaidOverTheModelsDefaults() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary),
                AetherChatOptions.builder().model("cheap").temperature(0.7).maxTokens(100).build());

        model.call(new Prompt("hello", ChatOptions.builder().temperature(0.1).build()));

        assertThat(primary.lastRequest().model()).isEqualTo("cheap");
        assertThat(primary.lastRequest().temperature()).isEqualTo(0.1);
        assertThat(primary.lastRequest().options().maxTokens()).isEqualTo(100);
    }

    @Test
    void aetherOptionsWithoutAModelFallBackToTheDefaultRoute() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary),
                AetherChatOptions.builder().model("cheap").temperature(0.7).build());

        model.call(new Prompt("hello", AetherChatOptions.builder().maxTokens(5).build()));

        assertThat(primary.lastRequest().model()).isEqualTo("cheap");
        assertThat(primary.lastRequest().temperature()).as("Aether options are taken as given, not merged").isNull();
        assertThat(primary.lastRequest().options().maxTokens()).isEqualTo(5);
    }

    @Test
    void aCallWithNoModelAnywhereIsRefusedBeforeAnyProviderIsCalled() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary), AetherChatOptions.builder().build());

        assertThatIllegalArgumentException()
                .isThrownBy(() -> model.call(new Prompt("hello")))
                .withMessageContaining("aether.spring-ai.chat.options.model");
        assertThat(primary.callCount()).isZero();
    }

    @Test
    void thePenaltiesOfSpringAisPortableOptionsReachTheProvider() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        ChatResponse response = model.call(new Prompt("hello", ChatOptions.builder().frequencyPenalty(0.5).presencePenalty(-0.5).build()));

        assertThat(primary.lastRequest().options()).isEqualTo(GenerationOptions.NONE.withFrequencyPenalty(0.5).withPresencePenalty(-0.5));
        assertThat(response.getMetadata().<List<String>>get(AetherMetadata.IGNORED_PARAMETERS)).isEmpty();
    }

    @Test
    void logitBiasAndParallelToolCallsAreOptionsOfAether() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatOptions options = AetherChatOptions.builder().model("smart").logitBias(Map.of("50256", -100)).parallelToolCalls(false).build();

        chatModelOn(AetherTestGateway.of(primary)).call(new Prompt("hello", options));

        assertThat(primary.lastRequest().options())
                .isEqualTo(GenerationOptions.NONE.withLogitBias(Map.of("50256", -100)).withParallelToolCalls(false));
        assertThat(options.mutate().build()).isEqualTo(options).hasSameHashCodeAs(options);
        assertThat(options.mutate().parallelToolCalls(true).build()).isNotEqualTo(options);
        assertThat(options.mutate().logitBias(null).build()).isNotEqualTo(options);
        assertThat(options.mutate().strictParameters(true).build()).isNotEqualTo(options);
    }

    @Test
    void theResponseNamesTheParametersTheProviderIgnored() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY).alwaysReplies("ok");
        AetherChatOptions options = AetherChatOptions.builder().model("smart").seed(7L).frequencyPenalty(0.5).temperature(0.2).build();

        ChatResponse response = chatModelOn(AetherTestGateway.of(primary)).call(new Prompt("hello", options));

        assertThat(response.getMetadata().<List<String>>get(AetherMetadata.IGNORED_PARAMETERS)).containsExactly("seed", "frequency_penalty");
    }

    @Test
    void strictParametersRefuseACallInsteadOfIgnoringAnOption() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.SEED).alwaysReplies("ok");
        AetherChatModel model = AetherChatModel.builder().chat(AetherTestGateway.of(primary)).stream(AetherTestGateway.of(primary))
                .defaultOptions(AetherChatOptions.builder().model("smart").strictParameters(true).build()).build();

        assertThatExceptionOfType(AetherNonTransientAiException.class)
                .isThrownBy(() -> ChatClient.create(model).prompt().user("hello").options(AetherChatOptions.builder().seed(7L)).call().content())
                .withMessageContaining("seed")
                .satisfies(refused -> assertThat(refused.errorCode()).isEqualTo("unsupported_parameter"));
        assertThat(primary.callCount()).isZero();
    }

    @Test
    void reportsUsageFinishReasonModelAndResponseId() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("A long answer").usage(Usage.withCache(100, 20, 30, 50)).finishReason("length").model("gpt-4o-2024-08-06"));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        ChatResponse response = model.call(new Prompt("hello"));

        assertThat(response.getResult().getOutput().getText()).isEqualTo("A long answer");
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("length");
        assertThat(response.getMetadata().getModel()).isEqualTo("gpt-4o-2024-08-06");
        assertThat(response.getMetadata().getId()).isNotBlank();
        org.springframework.ai.chat.metadata.Usage usage = response.getMetadata().getUsage();
        assertThat(usage.getPromptTokens()).isEqualTo(180);
        assertThat(usage.getCompletionTokens()).isEqualTo(20);
        assertThat(usage.getTotalTokens()).isEqualTo(200);
        assertThat(usage.getCacheWriteInputTokens()).isEqualTo(30L);
        assertThat(usage.getCacheReadInputTokens()).isEqualTo(50L);
        assertThat(usage.getNativeUsage()).isEqualTo(Usage.withCache(100, 20, 30, 50));
    }

    @Test
    void reportsWhichProviderServedTheCall() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        ChatResponse response = model.call(new Prompt("hello"));

        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("primary");
        assertThat(response.getMetadata().<Integer>get(AetherMetadata.ATTEMPTS)).isEqualTo(1);
        assertThat(response.getMetadata().<List<String>>get(AetherMetadata.FAILOVER_CHAIN)).containsExactly("primary");
    }

    @Test
    void theModelsOptionsAreTheDefaultsItWasBuiltWith() {
        AetherChatOptions defaults = AetherChatOptions.builder().model("cheap").temperature(0.7).build();
        AetherChatModel model = chatModelOn(AetherTestGateway.of(MockLlm.named("primary")), defaults);

        assertThat(model.getOptions()).isEqualTo(defaults);
    }
}
