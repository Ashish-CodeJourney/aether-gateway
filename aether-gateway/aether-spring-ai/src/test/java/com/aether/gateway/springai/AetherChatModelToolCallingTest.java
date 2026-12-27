package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.function.FunctionToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.aether.gateway.springai.Gateways.chatModelOn;
import static com.aether.gateway.testkit.RequestMatchers.request;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

class AetherChatModelToolCallingTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    record OrderQuery(int orderId) {
    }

    static final class OrderTools {

        private final List<Integer> lookedUp = new CopyOnWriteArrayList<>();

        @Tool(name = "lookup_order", description = "Looks up the status of an order")
        String lookupOrder(int orderId) {
            lookedUp.add(orderId);
            return "shipped";
        }
    }

    private static ToolCallback lookupOrderCallback() {
        return FunctionToolCallback.builder("lookup_order", (OrderQuery query) -> "shipped")
                .description("Looks up the status of an \"order\"")
                .inputType(OrderQuery.class)
                .build();
    }

    private static MockLlm asksForTheOrderThenAnswers(String name) {
        MockLlm llm = MockLlm.named(name);
        llm.when(request().matching("carries a tool result", AetherChatModelToolCallingTest::carriesAToolResult))
                .thenReply("Order 42 has shipped");
        llm.when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{\"orderId\":42}");
        return llm;
    }

    private static boolean carriesAToolResult(ChatCompletionRequest request) {
        return request.messages().stream().anyMatch(message -> "tool".equals(message.role()));
    }

    @Test
    void sendsEachToolAsAnOpenAiFormatFunctionDefinition() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        ToolCallback callback = lookupOrderCallback();

        model.call(new Prompt("Where is order 42?", AetherChatOptions.builder().toolCallbacks(callback).build()));

        assertThat(primary.lastRequest().tools()).hasSize(1);
        JsonNode definition = JSON.readTree(primary.lastRequest().tools().getFirst());
        assertThat(definition.path("type").asString()).isEqualTo("function");
        assertThat(definition.path("function").path("name").asString()).isEqualTo("lookup_order");
        assertThat(definition.path("function").path("description").asString()).isEqualTo("Looks up the status of an \"order\"");
        assertThat(definition.path("function").path("parameters"))
                .isEqualTo(JSON.readTree(callback.getToolDefinition().inputSchema()));
        assertThat(primary.lastRequest().toolChoice()).isNull();
    }

    @Test
    void returnsTheToolCallsTheProviderAskedFor() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.toolCall("lookup_order", "{\"orderId\":42}").andToolCall("lookup_customer", "{\"id\":7}"));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        ChatResponse response = model.call(new Prompt("Where is order 42?", AetherChatOptions.builder().toolCallbacks(lookupOrderCallback()).build()));

        assertThat(response.hasToolCalls()).isTrue();
        assertThat(response.getResult().getOutput().getToolCalls()).containsExactly(
                new AssistantMessage.ToolCall("call_1", "function", "lookup_order", "{\"orderId\":42}"),
                new AssistantMessage.ToolCall("call_2", "function", "lookup_customer", "{\"id\":7}"));
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("tool_calls");
    }

    @Test
    void sendsTheToolChoice() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        model.call(new Prompt("a", AetherChatOptions.builder().toolCallbacks(lookupOrderCallback()).toolChoice(AetherToolChoice.REQUIRED).build()));
        model.call(new Prompt("b", AetherChatOptions.builder().toolCallbacks(lookupOrderCallback()).toolChoice(AetherToolChoice.NONE).build()));
        model.call(new Prompt("c", AetherChatOptions.builder().toolCallbacks(lookupOrderCallback()).toolChoice(AetherToolChoice.AUTO).build()));
        model.call(new Prompt("d", AetherChatOptions.builder().toolCallbacks(lookupOrderCallback())
                .toolChoice(AetherToolChoice.function("lookup_order")).build()));

        assertThat(primary.requests()).extracting(ChatCompletionRequest::toolChoice).containsExactly(
                "\"required\"", "\"none\"", "\"auto\"", "{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\"}}");
    }

    @Test
    void chatClientRunsTheToolAndSendsItsResultBackThroughTheGateway() {
        MockLlm primary = asksForTheOrderThenAnswers("primary");
        AetherTestGateway gateway = AetherTestGateway.of(primary);
        OrderTools tools = new OrderTools();

        String answer = ChatClient.create(chatModelOn(gateway)).prompt()
                .system("You are a support agent")
                .user("Where is order 42?")
                .tools(tools)
                .call()
                .content();

        assertThat(answer).isEqualTo("Order 42 has shipped");
        assertThat(tools.lookedUp).containsExactly(42);
        assertThat(primary.callCount()).isEqualTo(2);
        assertThat(primary.lastRequest().messages()).containsExactly(
                new ChatMessage("system", "You are a support agent"),
                new ChatMessage("user", "Where is order 42?"),
                new ChatMessage("assistant", "", List.of(new ToolCall("call_1", "function", "lookup_order", "{\"orderId\":42}")), null),
                new ChatMessage("tool", "\"shipped\"", List.of(), "call_1"));
        assertThat(primary.lastRequest().tools()).as("the tools stay on offer for the second turn").hasSize(1);
    }

    @Test
    void theToolRoundTripFailsOverLikeAnyOtherCall() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = asksForTheOrderThenAnswers("fallback");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);
        OrderTools tools = new OrderTools();

        String answer = ChatClient.create(chatModelOn(gateway)).prompt().user("Where is order 42?").tools(tools).call().content();

        assertThat(answer).isEqualTo("Order 42 has shipped");
        assertThat(tools.lookedUp).containsExactly(42);
        assertThatAether(gateway).usedProvider("fallback").madeNoExternalProviderCalls();
    }

    @Test
    void chatClientOptionsAreLaidOverTheModelsDefaults() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary),
                AetherChatOptions.builder().model("cheap").temperature(0.7).seed(3L).build());

        ChatClient.create(model).prompt().user("hello")
                .options(AetherChatOptions.builder().model("smart").maxTokens(64).toolChoice(AetherToolChoice.NONE))
                .call().content();

        assertThat(primary.lastRequest().model()).isEqualTo("smart");
        assertThat(primary.lastRequest().temperature()).isEqualTo(0.7);
        assertThat(primary.lastRequest().options().maxTokens()).isEqualTo(64);
        assertThat(primary.lastRequest().options().seed()).isEqualTo(3L);
        assertThat(primary.lastRequest().toolChoice()).isEqualTo("\"none\"");
    }
}
