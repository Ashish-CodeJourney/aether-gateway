package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.memory.repository.jdbc.SqliteChatMemoryRepositoryDialect;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An answer remembers the gateway's own message, so that what works on
 * message objects, such as a recording of the TestKit, knows it when it
 * comes back. Nobody else can tell.
 */
class AnswerKeepsItsGatewayMessageTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ChatMessage SAID = ChatMessage.assistant("Mail bob@example.com");
    private static final ChatMessage CALLS = new ChatMessage("assistant", "Let me look.", List.of(new ToolCall("call_1", "function", "find", "{\"q\": 1}")), null);
    private static final ChatMessage THOUGHT = new ChatMessage("assistant", "Yes.", List.of(), null, null, List.of(ThinkingBlock.thinking("Hm", "signature")));

    static Stream<ChatMessage> answers() {
        return Stream.of(SAID, CALLS, THOUGHT, ChatMessage.assistant(""));
    }

    /** Asks with this message in the history and gives what the gateway was sent for it. */
    private static ChatMessage sentFor(AssistantMessage earlier) {
        List<ChatCompletionRequest> asked = new ArrayList<>();
        AetherChatModel model = AetherChatModel.builder().chat(request -> {
            asked.add(request);
            return answering(ChatMessage.assistant("ok"));
        }).stream(request -> {
            throw new UnsupportedOperationException();
        }).defaultOptions(AetherChatOptions.builder().model("support").build()).build();
        model.call(new Prompt(List.of(new UserMessage("Who?"), earlier, new UserMessage("Sure?"))));
        return asked.getFirst().messages().get(1);
    }

    private static ProviderResponse.Completion answering(ChatMessage message) {
        return new ProviderResponse.Completion(new ChatCompletionResponse("1", "chat.completion", 0, "m", List.of(new ChatCompletionChoice(0, message, "stop")), null));
    }

    private static AssistantMessage returned(ChatMessage answer) {
        return ChatResponses.from(answering(answer)).getResult().getOutput();
    }

    /** As every answer was built before it kept anything. */
    private static AssistantMessage plain(ChatMessage answer) {
        return AssistantMessage.builder().content(answer.content()).toolCalls(ChatResponses.toolCalls(answer.toolCalls())).build();
    }

    @Test
    void theGatewayIsSentItsOwnMessageObject() {
        assertThat(sentFor(returned(SAID))).isSameAs(SAID);
        assertThat(sentFor(returned(CALLS))).isSameAs(CALLS);
    }

    @ParameterizedTest
    @MethodSource("answers")
    void theGatewayIsSentWhatItWouldBeSentForAnyOtherMessage(ChatMessage answer) {
        assertThat(sentFor(returned(answer))).isEqualTo(sentFor(plain(answer)));
    }

    @Test
    void thinkingIsNotSentBackBecauseTheObjectHasIt() {
        assertThat(sentFor(returned(THOUGHT))).isEqualTo(ChatMessage.assistant("Yes."));
    }

    @ParameterizedTest
    @MethodSource("answers")
    void theMessageLooksLikeAnyOther(ChatMessage answer) {
        AssistantMessage returned = returned(answer);
        AssistantMessage plain = plain(answer);

        assertThat(returned).isEqualTo(plain).hasSameHashCodeAs(plain).hasToString(plain.toString());
        assertThat(plain).isEqualTo(returned);
        assertThat(returned.getMetadata()).isEqualTo(plain.getMetadata());
        assertThat(returned.getMedia()).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("answers")
    void inJsonItIsByteForByteTheSame(ChatMessage answer) {
        byte[] written = JSON.writeValueAsBytes(returned(answer));

        assertThat(written).isEqualTo(JSON.writeValueAsBytes(plain(answer)));
        assertThat(JSON.writeValueAsBytes(JSON.readValue(written, Map.class))).isEqualTo(JSON.writeValueAsBytes(JSON.readValue(JSON.writeValueAsBytes(plain(answer)), Map.class)));
    }

    @Test
    void springAisOwnChatMemoryStoresTheSameRows(@TempDir Path dir) {
        DriverManagerDataSource database = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("memory.db"));
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/ai/chat/memory/repository/jdbc/schema-sqlite.sql")).execute(database);
        JdbcChatMemoryRepository memory = JdbcChatMemoryRepository.builder().dataSource(database).dialect(new SqliteChatMemoryRepositoryDialect()).build();

        memory.saveAll("returned", answers().<Message>map(AnswerKeepsItsGatewayMessageTest::returned).toList());
        memory.saveAll("plain", answers().<Message>map(AnswerKeepsItsGatewayMessageTest::plain).toList());

        assertThat(rows(database, "returned")).isNotEmpty().isEqualTo(rows(database, "plain"));
        assertThat(memory.findByConversationId("returned")).isEqualTo(memory.findByConversationId("plain"));
    }

    private static List<Map<String, Object>> rows(DriverManagerDataSource database, String conversation) {
        List<Map<String, Object>> rows = new JdbcTemplate(database).queryForList("SELECT * FROM SPRING_AI_CHAT_MEMORY WHERE conversation_id = ?", conversation);
        rows.forEach(row -> {
            row.remove("conversation_id");
            row.remove("timestamp");
        });
        return rows;
    }
}
