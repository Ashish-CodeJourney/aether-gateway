package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineExecutionResults;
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
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** A secret only the test's annotation names is told as little as one the settings do, under both annotations. */
@RunsFixtures
@ExtendWith(OutputCaptureExtension.class)
class ChosenSecretIsNotToldTest {

    private static final String PIN = "walnut-harbour-58213";
    private static final String PHRASE = "tangerine-lighthouse";

    @TempDir
    Path cassettes;

    private EngineExecutionResults run(String mode, Class<?> fixture) {
        return Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture);
    }

    private static List<Throwable> thrownIn(EngineExecutionResults results) {
        return results.testEvents().finished().stream()
                .flatMap(event -> event.getRequiredPayload(TestExecutionResult.class).getThrowable().stream()).toList();
    }

    private static void tellsNothing(CapturedOutput output, List<Throwable> failures) {
        assertThat(failures).isNotEmpty().allSatisfy(failure -> {
            StringWriter said = new StringWriter();
            failure.printStackTrace(new PrintWriter(said, true));
            assertThat(said.toString()).doesNotContain(PIN.substring(0, 6), PIN.substring(PIN.length() - 6), PHRASE.substring(0, 6), "lighthouse");
        });
        assertThat(output.getAll()).doesNotContain(PIN, PHRASE);
    }

    interface FailsInEveryWay {
        @Test
        default void inAnException(@Autowired Environment settings) {
            throw new IllegalStateException("bad pin " + settings.getProperty("crm.pin"), new IOException("for " + PHRASE));
        }

        @Test
        default void inAnAssertion(@Autowired Environment settings) {
            assertThat(settings.getProperty("crm.pin")).isEqualTo("something else");
        }
    }

    interface FailsAroundTheTest {
        @Test
        default void passes() {
        }
    }

    private static final String SETTING = "crm.pin=" + PIN;
    private static final String ROUTING = "aether.routing.location=classpath:routing-to-record.yaml";
    private static final String HOSTS = "aether.security.allowed-provider-hosts=localhost";

    @TestConfiguration(proxyBeanMethods = false)
    static class EchoingModel {
        @Bean
        ChatModel echo() {
            return prompt -> {
                if (prompt.getContents().contains("refuse")) {
                    throw new IllegalStateException("refused " + prompt.getContents());
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage("fine"))));
            };
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class}, properties = SETTING)
    @SpringAiCassettes
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class OnAModel implements FailsInEveryWay {
        @Test
        void inWhatTheModelSays(@Autowired ChatModel model) {
            model.call("refuse " + PIN + " and " + PHRASE);
        }

        @Test
        void inWhatTheModelSaysAndNobodyHears(@Autowired ChatModel model) {
            try {
                model.call("refuse " + PIN + " and " + PHRASE);
            } catch (RuntimeException caught) {
                // the application copes
            }
        }

        @Test
        void inTheNameOfAModel(@Autowired ChatModel model) {
            model.call(new Prompt("hi", ChatOptions.builder().model("tuned-" + PIN).build()));
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = {ROUTING, HOSTS, SETTING})
    @AetherSpringTest
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class OnTheRouter implements FailsInEveryWay {
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class}, properties = SETTING)
    @SpringAiCassettes
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class BeforeATestOnAModel implements FailsAroundTheTest {
        @BeforeEach
        void prepares() {
            throw new IllegalStateException("bad pin " + PIN);
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = {ROUTING, HOSTS, SETTING})
    @AetherSpringTest
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class AfterATestOnTheRouter implements FailsAroundTheTest {
        @AfterEach
        void tidiesUp() {
            throw new IllegalStateException("bad pin " + PIN);
        }
    }

    @ParameterizedTest
    @ValueSource(classes = {OnAModel.class, OnTheRouter.class, BeforeATestOnAModel.class, AfterATestOnTheRouter.class})
    void aFailureWhileRecordingDoesNotTellIt(Class<?> fixture, CapturedOutput output) {
        tellsNothing(output, thrownIn(run("record", fixture)));
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class}, properties = SETTING)
    @SpringAiCassettes
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class GivesUpOnAModel {
        @Test
        void isGivenUp(@Autowired Environment settings) {
            Assumptions.assumeTrue(false, "not with " + settings.getProperty("crm.pin"));
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = {ROUTING, HOSTS, SETTING})
    @AetherSpringTest
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class GivesUpOnTheRouter {
        @Test
        void isGivenUp(@Autowired Environment settings) {
            Assumptions.assumeTrue(false, "not with " + settings.getProperty("crm.pin"));
        }
    }

    @ParameterizedTest
    @ValueSource(classes = {GivesUpOnAModel.class, GivesUpOnTheRouter.class})
    void aFailedAssumptionIsStillNoFailure(Class<?> fixture, CapturedOutput output) {
        EngineExecutionResults results = run("record", fixture);

        assertThat(results.testEvents().aborted().count()).isEqualTo(1);
        tellsNothing(output, thrownIn(results));
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class}, properties = SETTING)
    @SpringAiCassettes
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class AsksAModelSomethingElse {
        @Test
        void inTheOpen(@Autowired ChatModel model) {
            model.call("I am " + PIN + " of " + PHRASE);
        }

        @Test
        void hidden(@Autowired ChatModel model) {
            try {
                model.call("I am " + PIN + " of " + PHRASE);
            } catch (Throwable everything) {
                // what an application's catch-all does
            }
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = {ROUTING, HOSTS, SETTING})
    @AetherSpringTest
    @AetherCassette(alsoSecret = "crm.pin", alsoSecretValues = PHRASE)
    static class AsksTheRouterSomethingElse {
        @Test
        void inTheOpen(@Autowired SupportApplication.Assistant assistant) {
            assistant.answer("I am " + PIN + " of " + PHRASE);
        }

        @Test
        void hidden(@Autowired SupportApplication.Assistant assistant) {
            assistant.answerWhateverHappens("I am " + PIN + " of " + PHRASE);
        }
    }

    @ParameterizedTest
    @ValueSource(classes = {AsksAModelSomethingElse.class, AsksTheRouterSomethingElse.class})
    void aMismatchDoesNotTellIt(Class<?> fixture, CapturedOutput output) throws IOException {
        for (String test : List.of("inTheOpen", "hidden")) {
            Path cassette = cassettes.resolve(getClass().getSimpleName() + "." + fixture.getSimpleName()).resolve(test + ".json");
            Files.createDirectories(cassette.getParent());
            Files.writeString(cassette, """
                    {"version":2,"format":"aether-cassette","interactions":[{"provider":"p","operation":"chat",
                     "request":{"model":"m","messages":[{"role":"user","content":"I am somebody"}]},
                     "response":{"id":"1","object":"chat.completion","created":0,"model":"m","choices":[
                       {"index":0,"message":{"role":"assistant","content":"fine"},"finishReason":"stop"}]}}]}""");
        }
        List<Throwable> failures = thrownIn(run("replay", fixture));

        assertThat(failures).hasSize(2).allSatisfy(failure -> assertThat(failure).hasMessageContaining("I am somebody").hasMessageContaining("[SECRET_"));
        tellsNothing(output, failures);
        assertThat(Stream.of(cassettes.toFile().list())).hasSize(1);
    }
}
