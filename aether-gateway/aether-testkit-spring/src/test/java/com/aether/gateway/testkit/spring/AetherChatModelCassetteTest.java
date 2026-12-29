package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Spring AI's ChatClient on Aether's chat model, recorded with the providers of the routing file: what was masked reaches the provider as it was said. */
@RunsFixtures
class AetherChatModelCassetteTest {

    private static final Duration SOON = Duration.ofSeconds(20);

    @TempDir
    Path cassettes;

    private List<Throwable> failuresOf(String mode, Class<?> fixture) {
        return Engine.failures(Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture));
    }

    /** Answers with the address of whoever the conversation is about. */
    private static ProviderOnASocket addressBook() {
        return new ProviderOnASocket(body -> {
            String address = (body.contains("Bob") ? "bob" : "ann") + "@example.com";
            if (body.contains("\"stream\":true")) {
                return ProviderOnASocket.streamed("Mail ", address.substring(0, 5), address.substring(5) + " today");
            }
            return body.contains("Look up") && !body.contains("tool_call_id") && !body.contains("And again?")
                    ? ProviderOnASocket.toolCall("find", "{\"email\":\"" + address + "\"}")
                    : ProviderOnASocket.text("Mail " + address);
        });
    }

    static final class Directory {
        @Tool
        public String find(String email) {
            return "Found";
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TheKeyIsSet {
        @Bean
        ProviderAdapterContext environmentWithTheKey() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of("RECORDING_TEST_LLM", "zebra-crossing-0123456789"));
        }
    }

    @Fixture
    @AetherSpringTest
    @AetherCassette
    @SpringBootTest(classes = {SupportApplication.class, TheKeyIsSet.class}, properties = {
            "aether.routing.location=classpath:routing-to-record.yaml", "aether.security.allowed-provider-hosts=localhost",
            "aether.spring-ai.chat.options.model=support", "spring.ai.model.chat=aether"})
    abstract static class OnAether {

        @Autowired
        ChatClient.Builder client;

        final ChatMemory memory = MessageWindowChatMemory.builder().build();

        ChatClient.ChatClientRequestSpec asking(String conversation, String question) {
            return client.clone().build().prompt().user(question).advisors(MessageChatMemoryAdvisor.builder(memory).build())
                    .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, conversation));
        }
    }

    static class AsksFurther extends OnAether {
        static final ProviderOnASocket PROVIDER = addressBook();

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", PROVIDER::baseUrl);
        }

        @Test
        void inTwoConversationsAtOnce() {
            Stream.of("Bob", "Ann").forEach(name -> assertThat(asking(name, "How do I reach " + name + "?").call().content()).startsWith("Mail "));
            Stream.of("Bob", "Ann").forEach(name -> assertThat(asking(name, "And again?").call().content()).startsWith("Mail "));
        }
    }

    static class LooksUp extends OnAether {
        static final ProviderOnASocket PROVIDER = addressBook();

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", PROVIDER::baseUrl);
        }

        @Test
        void withATool() {
            assertThat(asking("one", "Look up Bob").tools(new Directory()).call().content()).startsWith("Mail ");
            assertThat(asking("one", "And again?").tools(new Directory()).call().content()).startsWith("Mail ");
        }
    }

    static class Streams extends OnAether {
        static final ProviderOnASocket PROVIDER = addressBook();

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", PROVIDER::baseUrl);
        }

        private void twice() {
            Stream.of("How do I reach Bob?", "And again?")
                    .forEach(question -> asking("one", question).stream().content().collectList().block(SOON));
        }

        @Test
        void masking() {
            twice();
        }

        @Test
        @AetherCassette(maskPersonalData = false)
        void notMasking() {
            twice();
        }
    }

    private static List<String> bodiesWith(ProviderOnASocket provider, String text) {
        return provider.received().stream().map(ProviderOnASocket.Received::body).filter(body -> body.contains(text)).toList();
    }

    @Test
    void aFurtherQuestionIsRecordedWithTheAddressOfItsOwnConversation() {
        assertThat(failuresOf("record", AsksFurther.class)).isEmpty();

        assertThat(AsksFurther.PROVIDER.received()).hasSize(4);
        List<String> further = bodiesWith(AsksFurther.PROVIDER, "And again?");
        assertThat(further).hasSize(2).noneMatch(body -> body.contains("[EMAIL_"));
        assertThat(further.getFirst()).contains("Bob", "Mail bob@example.com").doesNotContain("ann@");
        assertThat(further.getLast()).contains("Ann", "Mail ann@example.com").doesNotContain("bob@");

        assertThat(failuresOf("replay", AsksFurther.class)).isEmpty();
        assertThat(AsksFurther.PROVIDER.received()).hasSize(4);
    }

    @Test
    void aToolLoopWithAnAddressInTheArgumentsIsRecordedAndReplayed() {
        assertThat(failuresOf("record", LooksUp.class)).isEmpty();

        assertThat(LooksUp.PROVIDER.received()).hasSize(3);
        assertThat(bodiesWith(LooksUp.PROVIDER, "tool_call_id")).isNotEmpty()
                .allSatisfy(body -> assertThat(body).contains("bob@example.com").doesNotContain("[EMAIL_"));

        assertThat(failuresOf("replay", LooksUp.class)).isEmpty();
        assertThat(LooksUp.PROVIDER.received()).hasSize(3);
    }

    /** Spring AI puts the pieces of a stream together in a message of its own, which nobody can know again. */
    @Test
    void aStreamedAnswerWithAMaskedValueIsRefusedInTheNextTurnUnlessTheMaskingIsOff() {
        assertThat(failuresOf("record", Streams.class)).singleElement().satisfies(refusal -> assertThat(refusal)
                .rootCause().isInstanceOf(AssertionError.class).hasMessageContaining("[EMAIL_1]").hasMessageContaining("message object")
                .hasMessageContaining("maskPersonalData = false").message().doesNotContain("bob@"));
        assertThat(Streams.PROVIDER.received()).noneMatch(request -> request.body().contains("[EMAIL_"));
    }
}
