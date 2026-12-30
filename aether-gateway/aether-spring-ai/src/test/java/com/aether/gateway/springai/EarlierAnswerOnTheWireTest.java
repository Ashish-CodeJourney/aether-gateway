package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.starter.AetherAutoConfiguration;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** What a provider is sent for an earlier answer does not depend on whether it is the message object the model returned or one built from its text and tool calls. */
class EarlierAnswerOnTheWireTest {

    private static final Map<String, String> SETTINGS = Map.of(
            "azure-openai", "endpoint: BASE",
            "bedrock", "region: us-east-1, baseUrl: BASE",
            "bedrock-converse", "region: us-east-1, baseUrl: BASE",
            "vertex", "region: us-central1, project: p1, credentials: default, baseUrl: BASE");

    @TempDir
    Path dir;

    private static Collection<String> types() {
        return BuiltInProviderTypes.sorted().stream().filter(type -> !type.equals("echo")).toList();
    }

    private static String routing(String baseUrl) {
        return "providers:\n" + types().stream().map(type -> "  " + type + ": { type: " + type + ", "
                        + SETTINGS.getOrDefault(type, "baseUrl: BASE").replace("BASE", baseUrl) + " }\n").collect(Collectors.joining())
                + "routes:\n" + types().stream().map(type -> "  - { alias: to-" + type + ", chain: [ { provider: " + type + ", model: the-model } ] }\n").collect(Collectors.joining());
    }

    private static AssistantMessage returned(ChatMessage answer) {
        return ChatResponses.from(new ProviderResponse.Completion(new ChatCompletionResponse("1", "chat.completion", 0, "the-model",
                List.of(new ChatCompletionChoice(0, answer, "stop")), null))).getResult().getOutput();
    }

    private static AssistantMessage rebuilt(AssistantMessage message) {
        return AssistantMessage.builder().content(message.getText()).toolCalls(message.getToolCalls()).build();
    }

    private static List<Message> conversation(AssistantMessage called, AssistantMessage said) {
        return List.of(new UserMessage("Where is order 42?"), called,
                ToolResponseMessage.builder().responses(List.of(new ToolResponse("call_1", "find", "{\"at\":\"sea\"}"))).build(),
                said, new UserMessage("Since when?"));
    }

    @Test
    void everyProviderTypeIsSentTheSameBytes() throws IOException {
        AssistantMessage called = returned(new ChatMessage("assistant", "Let me look.", List.of(new ToolCall("call_1", "function", "find", "{\"order\": 42}")), null));
        AssistantMessage said = returned(ChatMessage.assistant("At \"sea\", b\u00f6b@example.com"));
        List<String> bodies = new CopyOnWriteArrayList<>();
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    if (request.getPath().contains("/token")) {
                        return new MockResponse().setHeader("Content-Type", "application/json").setBody("{\"access_token\":\"t\",\"expires_in\":3600,\"token_type\":\"Bearer\"}");
                    }
                    bodies.add(request.getBody().readUtf8());
                    return new MockResponse().setResponseCode(400).setBody("{}");
                }
            });
            server.start();
            String baseUrl = "http://localhost:" + server.getPort();
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                    .withPropertyValues("aether.routing.location=file:" + Files.writeString(dir.resolve("routing.yaml"), routing(baseUrl)),
                            "aether.security.allowed-provider-hosts=localhost")
                    .withBean(ProviderAdapterContext.class, () -> ProviderAdapterResolver.systemContext().withUserHome(dir.resolve("empty-home")).withEnvironment(Map.of(
                            "AWS_ACCESS_KEY_ID", "AKID", "AWS_SECRET_ACCESS_KEY", "secret", "AZURE_OPENAI_API_KEY", "key",
                            "GCE_METADATA_HOST", "localhost:" + server.getPort())))
                    .run(context -> types().forEach(type -> {
                        AetherChatModel model = AetherChatModel.builder().chat(context.getBean(ChatCompletionUseCase.class)).stream(context.getBean(ChatStreamUseCase.class))
                                .defaultOptions(AetherChatOptions.builder().model("to-" + type).build()).build();
                        bodies.clear();
                        assertThat(catchThrowable(() -> model.call(new Prompt(conversation(called, said))))).as(type).isNotNull();
                        assertThat(catchThrowable(() -> model.call(new Prompt(conversation(rebuilt(called), rebuilt(said)))))).as(type).isNotNull();

                        assertThat(bodies).as(type).hasSize(2);
                        assertThat(bodies.getFirst()).as(type).isEqualTo(bodies.getLast()).contains("Let me look.", "example.com");
                    }));
        }
    }
}
