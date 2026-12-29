package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whatever goes wrong, a message this module's tests fail with holds no
 * run of six characters of a configured secret, in the message, its
 * causes, what is printed or what is logged.
 */
@RunsFixtures
@ExtendWith(OutputCaptureExtension.class)
class NoSecretIsToldTest {

    private static final String KEY = "okapi-wandering-97531-lantern";
    private static final String PART = KEY.substring(4, 13);

    @TempDir
    Path cassettes;

    private List<Throwable> failuresOf(String mode, Class<?> fixture) {
        return failures(Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture));
    }

    private void assertTellsNothing(CapturedOutput output, String mode, Class<?> fixture, String... butSays) {
        List<Throwable> failures = failuresOf(mode, fixture);

        assertThat(failures).as("failures of %s", fixture.getSimpleName()).isNotEmpty().allSatisfy(failure -> {
            assertThat(everythingSaidBy(failure)).satisfies(NoSecretIsToldTest::holdsNoPartOfTheKey);
            Stream.of(butSays).forEach(kept -> assertThat(everythingSaidBy(failure)).contains(kept));
        });
        assertThat(output.getAll()).satisfies(NoSecretIsToldTest::holdsNoPartOfTheKey);
    }

    private static String everythingSaidBy(Throwable failure) {
        StringWriter said = new StringWriter();
        failure.printStackTrace(new PrintWriter(said, true));
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            said.append(cause.getMessage()).append('\n');
        }
        return said.toString();
    }

    private static void holdsNoPartOfTheKey(String text) {
        String said = text.toLowerCase(Locale.ROOT);
        assertThat(IntStream.rangeClosed(0, KEY.length() - 6).mapToObj(at -> KEY.substring(at, at + 6)).filter(said::contains)).isEmpty();
    }

    static final class Refuses implements ChatModel {
        @Override
        public ChatResponse call(Prompt prompt) {
            throw new IllegalStateException("call failed", new IOException("GET http://llm?key=" + KEY + " Incorrect API key provided: " + PART));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.error(new IllegalStateException("Incorrect API key provided: ..." + PART.toUpperCase(Locale.ROOT)));
        }
    }

    static final class Answers implements ChatModel {
        @Override
        public ChatResponse call(Prompt prompt) {
            return new ChatResponse(List.of(new Generation(new AssistantMessage("fine"))));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RefusingModel {
        @Bean
        ChatModel refuses() {
            return new Refuses();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AnsweringModel {
        @Bean
        ChatModel answers() {
            return new Answers();
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, RefusingModel.class}, properties = "crm.api-key=" + KEY)
    @SpringAiCassettes
    static class MeetsARefusal {
        @Test
        void catchesIt(@Autowired ChatModel model) {
            try {
                model.call("hi");
            } catch (RuntimeException caught) {
                // the application copes
            }
        }

        @Test
        void doesNot(@Autowired ChatModel model) {
            model.call("hi");
        }

        @Test
        void catchesItInAStream(@Autowired ChatModel model) {
            model.stream(new Prompt("hi")).onErrorComplete().collectList().block(Duration.ofSeconds(10));
        }

        @Test
        void doesNotInAStream(@Autowired ChatModel model) {
            model.stream(new Prompt("hi")).collectList().block(Duration.ofSeconds(10));
        }

        @Test
        void comparesWhatWasSaid(@Autowired ChatModel model) {
            try {
                model.call("hi");
            } catch (RuntimeException caught) {
                assertThat(caught.getCause().getMessage()).isEqualTo("something else");
            }
        }
    }

    @Test
    void aModelsOwnExceptionIsToldWithoutTheKey(CapturedOutput output) {
        assertTellsNothing(output, "record", MeetsARefusal.class, "Incorrect API key provided");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, AnsweringModel.class}, properties = "crm.api-key=" + KEY)
    @SpringAiCassettes
    abstract static class Asks {
        abstract String question();

        @Test
        @AetherCassette("questions")
        void asks(@Autowired ChatModel model) {
            model.call(question());
        }

        @Test
        @AetherCassette("questions")
        void asksAndHidesTheMismatch(@Autowired ChatModel model) {
            try {
                model.call(question());
            } catch (Throwable everything) {
                // what an application's catch-all does
            }
        }
    }

    static class AsksOneThing extends Asks {
        @Override
        String question() {
            return "Is this a key? " + PART + " or " + KEY;
        }
    }

    static class AsksAnother extends Asks {
        @Override
        String question() {
            return "Is this? " + PART + " or " + KEY;
        }
    }

    @Test
    void aMismatchShowsWhatWasAskedWithoutTheKey(CapturedOutput output) {
        assertThat(failuresOf("record", AsksOneThing.class)).isEmpty();

        assertTellsNothing(output, "replay", AsksAnother.class, "Is this a key?", "Is this?");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, AnsweringModel.class}, properties = "crm.api-key=" + KEY)
    @SpringAiCassettes
    static class NamesAModelAfterTheKey {
        @Test
        void asks(@Autowired ChatModel model) {
            model.call(new Prompt("hi", ChatOptions.builder().model("tuned-" + KEY).build()));
        }
    }

    @Test
    void aCassetteThatIsRefusedDoesNotSayForWhichSecret(CapturedOutput output) {
        assertTellsNothing(output, "record", NamesAModelAfterTheKey.class, "a configured secret value");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = "crm.api-key=" + KEY)
    @AetherSpringTest
    static class AsksWhatNobodyScripted {
        @Test
        void hidden(@Autowired SupportApplication.Assistant assistant) {
            assistant.answerWhateverHappens("I am " + KEY);
        }

        @Test
        void inTheOpen(@Autowired SupportApplication.Assistant assistant) {
            assistant.answer("I am " + PART);
        }
    }

    @Test
    void anUnscriptedRequestIsShownWithoutTheKey(CapturedOutput output) {
        assertTellsNothing(output, "replay", AsksWhatNobodyScripted.class, "I am ");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TheKeyIsSet {
        @Bean
        ProviderAdapterContext environmentWithTheKey() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of("RECORDING_TEST_LLM", KEY));
        }
    }

    @Fixture
    @SpringBootTest(classes = {SupportApplication.class, TheKeyIsSet.class}, properties = {
            "aether.routing.location=classpath:routing-to-record.yaml", "aether.security.allowed-provider-hosts=localhost"})
    @AetherSpringTest
    @AetherCassette
    static class TellsWhatTheProviderSaid {
        static final ProviderOnASocket PROVIDER = new ProviderOnASocket(body ->
                "{\"error\":{\"code\":\"no\",\"message\":\"Incorrect API key provided: " + PART + " in " + KEY + "\"}}");

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", PROVIDER::baseUrl);
        }

        private static ChatCompletionRequest hi(boolean stream) {
            return new ChatCompletionRequest("support", List.of(new ChatMessage("user", "hi")), stream);
        }

        @Test
        void inAnAnswer(@Autowired ChatCompletionUseCase chat) {
            assertThat(chat.complete(hi(false))).isInstanceOf(ProviderResponse.Completion.class);
        }

        @Test
        void inAStream(@Autowired ChatStreamUseCase streams) {
            JdkFlowAdapter.flowPublisherToFlux(streams.stream(hi(true))).collectList().block(Duration.ofSeconds(20));
        }
    }

    @Test
    void whatAProviderSaysThroughTheRouterIsToldWithoutTheKey(CapturedOutput output) {
        assertTellsNothing(output, "record", TellsWhatTheProviderSaid.class);
        assertThat(TellsWhatTheProviderSaid.PROVIDER.received()).isNotEmpty();
    }

    @SpringBootTest(classes = SupportApplication.class, properties = "crm.api-key=" + KEY)
    @AetherSpringTest
    abstract static class CannotStart {
        @Test
        void neverRuns() {
        }
    }

    @Fixture
    @TestPropertySource(properties = "aether.routing.location=file:/etc/" + KEY + "/routing.yaml")
    static class HasNoRoutingFile extends CannotStart {
    }

    @Fixture
    @TestPropertySource(properties = {
            "aether.routing.location=classpath:routing-with-a-secret.yaml", "SECRET_IN_THE_ROUTING_FILE=ftp://user:" + KEY + "@nowhere"})
    static class HasAnAddressThatIsRefused extends CannotStart {
    }

    @Test
    void aContextThatCannotStartDoesNotSayTheSecretsInItsSettings(CapturedOutput output) {
        assertTellsNothing(output, "replay", HasNoRoutingFile.class, "there is none at");
        assertTellsNothing(output, "replay", HasAnAddressThatIsRefused.class, "hosted");
    }

    @Test
    void nothingWasWrittenInAnyOfThese() throws IOException {
        failuresOf("record", MeetsARefusal.class);
        failuresOf("record", NamesAModelAfterTheKey.class);

        try (Stream<Path> files = Files.walk(cassettes)) {
            assertThat(files.filter(Files::isRegularFile)).isEmpty();
        }
    }
}
