package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static org.assertj.core.api.Assertions.assertThat;

/** Test classes with the same configuration share one application context, and their tests still never meet. */
@RunsFixtures
class SharedContextTest {

    static final int TESTS = 12;

    private static void askAndCheck(SupportApplication.Assistant assistant, AetherTestGateway gateway, MockLlm primary, String mine) {
        primary.alwaysReplies("answer to " + mine);
        assertThat(assistant.answer(mine)).isEqualTo("answer to " + mine);
        assertThat(gateway.calls()).hasSize(1);
        assertThat(primary.lastRequest().messages().getFirst().content()).isEqualTo(mine);
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = "shared.by=two-classes")
    @AetherSpringTest
    static class OneClass {

        static final Set<ApplicationContext> CONTEXTS = ConcurrentHashMap.newKeySet();

        @RepeatedTest(TESTS)
        void asks(RepetitionInfo repetition, @Autowired ApplicationContext context, @Autowired SupportApplication.Assistant assistant,
                  AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
            CONTEXTS.add(context);
            askAndCheck(assistant, gateway, primary, "one " + repetition.getCurrentRepetition());
        }

        @Test
        void asksAsWell(@Autowired SupportApplication.Assistant assistant, AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
            askAndCheck(assistant, gateway, primary, "another method");
        }
    }

    @Fixture
    @DisplayName("annotations that do not configure the context make no difference")
    @SpringBootTest(classes = SupportApplication.class, properties = "shared.by=two-classes")
    @AetherSpringTest
    static class AnotherClass {

        static final Set<ApplicationContext> CONTEXTS = ConcurrentHashMap.newKeySet();

        @RepeatedTest(TESTS)
        void asks(RepetitionInfo repetition, @Autowired ApplicationContext context, @Autowired SupportApplication.Assistant assistant,
                  AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
            CONTEXTS.add(context);
            askAndCheck(assistant, gateway, primary, "two " + repetition.getCurrentRepetition());
        }
    }

    @Test
    void parallelTestsOfClassesThatShareAContextSeeOnlyTheirOwnCalls() {
        EngineExecutionResults results = Engine.run(Map.of(), OneClass.class, AnotherClass.class);

        assertThat(failures(results)).isEmpty();
        results.testEvents().assertStatistics(stats -> stats.succeeded(2 * TESTS + 1));
        assertThat(OneClass.CONTEXTS).hasSize(1).isEqualTo(AnotherClass.CONTEXTS);
    }

    static final CountDownLatch BOTH_RUNNING = new CountDownLatch(2);

    private static void meetTheOther() throws InterruptedException {
        BOTH_RUNNING.countDown();
        assertThat(BOTH_RUNNING.await(60, TimeUnit.SECONDS)).as("the other test runs at the same time").isTrue();
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = "context=left")
    @AetherSpringTest
    static class OnItsOwnContext {
        @Test
        void waitsForTheOther() throws InterruptedException {
            meetTheOther();
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = "context=right")
    @AetherSpringTest
    static class OnAnotherContext {
        @Test
        void waitsForTheOther() throws InterruptedException {
            meetTheOther();
        }
    }

    @Test
    void testsOnDifferentContextsRunAtTheSameTime() {
        assertThat(failures(Engine.run(Map.of(), OnItsOwnContext.class, OnAnotherContext.class))).isEmpty();
    }
}
