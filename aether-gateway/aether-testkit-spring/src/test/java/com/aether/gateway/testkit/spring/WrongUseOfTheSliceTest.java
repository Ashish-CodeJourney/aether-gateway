package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.List;
import java.util.Map;

import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;

/** Mistakes with the slice fail with a message that says what to do. */
@RunsFixtures
class WrongUseOfTheSliceTest {

    private static Throwable failureOf(Class<?> fixture) {
        return onlyFailure(Engine.run(Map.of(), fixture));
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class NamesAProviderTheFileDoesNotHave {
        @Test
        void wantsABackup(@AetherMock("backup") MockLlm backup) {
        }
    }

    @Test
    void anUnknownProviderNameListsTheOnesOfTheRoutingFile() {
        assertThat(failureOf(NamesAProviderTheFileDoesNotHave.class)).hasMessageContaining(
                "@AetherMock(\"backup\") names a provider the application's routing file does not have. "
                        + "No mock provider named \"backup\" in this gateway. Mock providers: [fallback, primary, spare]");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class ScriptsNothing {
        @Test
        void catchesEverything(@Autowired SupportApplication.Assistant assistant) {
            assertThat(assistant.answerWhateverHappens("nobody scripted this")).isEqualTo("Sorry");
        }
    }

    @Test
    void anUnscriptedRequestFailsTheTestAlthoughTheApplicationCaughtIt() {
        assertThat(failureOf(ScriptsNothing.class)).isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("A MockLlm received a request that no scripted rule matches, and the test did not fail on it.")
                .hasMessageContaining("nobody scripted this").hasMessageContaining("expectUnmatchedRequests()");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class MeansToSendAnUnscriptedRequest {
        @Test
        void catchesEverything(@Autowired SupportApplication.Assistant assistant, AetherTestGateway gateway) {
            gateway.expectUnmatchedRequests();

            assertThat(assistant.answerWhateverHappens("nobody scripted this")).isEqualTo("Sorry");
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class ExpectsAnUnscriptedRequestInVain {
        @Test
        void sendsNone(AetherTestGateway gateway) {
            gateway.expectUnmatchedRequests();
        }
    }

    @Test
    void aTestCanExpectAnUnscriptedRequestAndThenNeedsOne() {
        assertThat(Engine.failures(Engine.run(Map.of(), MeansToSendAnUnscriptedRequest.class))).isEmpty();
        assertThat(failureOf(ExpectsAnUnscriptedRequestInVain.class)).hasMessageContaining("The test called expectUnmatchedRequests()");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = "aether.routing.location=classpath:no-such-file.yaml")
    @AetherSpringTest
    static class HasNoRoutingFile {
        @Test
        void neverRuns() {
        }
    }

    @Test
    void aMissingRoutingFileIsNamed() {
        assertThat(failureOf(HasNoRoutingFile.class)).hasMessageContaining("there is none at classpath:no-such-file.yaml");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = "aether.routing.location=classpath:routing-with-a-typo.yaml")
    @AetherSpringTest
    static class HasATypoInAProviderType {
        @Test
        void neverRuns() {
        }
    }

    @Test
    void aMistakeInTheRoutingFileFailsTheTestAsItWouldFailTheApplication() {
        assertThat(failureOf(HasATypoInAProviderType.class)).hasMessageContaining("anthropik");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AsksWhileStarting {
        @Bean
        InitializingBean asksTooEarly(ChatCompletionUseCase chat) {
            return () -> chat.complete(new ChatCompletionRequest("support", List.of(new ChatMessage("user", "too early")), false));
        }
    }

    @Fixture
    @SpringBootTest(classes = {SupportApplication.class, AsksWhileStarting.class})
    @AetherSpringTest
    static class CallsAModelWhileStarting {
        @Test
        void neverRuns() {
        }
    }

    @Test
    void aCallOutsideATestSaysThatNoTestWasRunning() {
        assertThat(failureOf(CallsAModelWhileStarting.class)).hasStackTraceContaining(
                "The application called Aether's router while no test was running on this application context.");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class WantsTheGatewayBeforeAll {
        @BeforeAll
        static void tooEarly(AetherTestGateway gateway) {
        }

        @Test
        void neverRuns() {
        }
    }

    @Test
    void theGatewayCannotBeTakenOutsideATest() {
        assertThat(failureOf(WantsTheGatewayBeforeAll.class)).hasMessageContaining("AetherTestGateway belongs to one test");
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    @SpringAiCassettes
    static class HasBothAnnotations {
        @Test
        void neverRuns() {
        }
    }

    @Test
    void theTwoAnnotationsDoNotGoTogether() {
        assertThat(failureOf(HasBothAnnotations.class)).hasMessageContaining("has both @AetherSpringTest and @SpringAiCassettes");
    }
}
