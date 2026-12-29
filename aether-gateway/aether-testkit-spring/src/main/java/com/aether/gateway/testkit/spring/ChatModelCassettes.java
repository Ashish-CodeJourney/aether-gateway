package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.cassette.CassetteSession;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** The cassette of the test running on one Spring AI application, and the chat models that answer from it. */
final class ChatModelCassettes implements TestSlice, BeanPostProcessor {

    private final CurrentTest<Tape> current = new CurrentTest<>("The application called a chat model");
    private final ConfigurableEnvironment environment;
    private final boolean onlyReplays;

    ChatModelCassettes(ConfigurableEnvironment environment, boolean onlyReplays) {
        this.environment = environment;
        this.onlyReplays = onlyReplays;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        return bean instanceof ChatModel model ? new CassetteChatModel(beanName, model, current::get) : bean;
    }

    @Override
    public boolean alwaysOnCassettes() {
        return true;
    }

    @Override
    public Running begin(Optional<Function<Secrets, CassetteSession>> cassette) {
        Tape tape = new Tape(cassette.orElseThrow().apply(Secrets.in(environment)), onlyReplays);
        current.begin(tape);
        return new RunningTest(tape);
    }

    /** One test's cassette, the live calls it could not record, and what the models really said. */
    record Tape(CassetteSession session, boolean standInKeys, List<Throwable> liveFailures, List<AssertionError> unknownAnswers,
                LiveMessages liveMessages) {

        private Tape(CassetteSession session, boolean standInKeys) {
            this(session, standInKeys, new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(), new LiveMessages(session::canHaveMasked));
        }

        void notRecorded(Throwable liveFailure) {
            liveFailures.add(liveFailure);
        }

        Prompt asTheModelKnowsIt(Prompt prompt) {
            try {
                return liveMessages.restoredIn(prompt);
            } catch (AssertionError unknown) {
                unknownAnswers.add(unknown);
                throw unknown;
            }
        }

        private Optional<AssertionError> swallowedFailure() {
            return unknownAnswers.stream().findFirst().or(this::firstLiveFailure);
        }

        private Optional<AssertionError> firstLiveFailure() {
            return liveFailures.stream().findFirst().map(failure -> new AssertionError(
                    "The cassette was not written: a live model call failed, and a failure cannot be recorded, because replay could not throw the "
                            + "provider's own exception. " + (standInKeys
                                    ? "This context was started to replay, with stand-in API keys. Ask for recording with the system property "
                                            + "aether.testkit.mode or the environment variable AETHER_TESTKIT_MODE, not in junit-platform.properties. "
                                    : "")
                            + "The failure was: " + failure, failure));
        }
    }

    private final class RunningTest implements Running {

        private final Tape tape;

        private RunningTest(Tape tape) {
            this.tape = tape;
        }

        @Override
        public Optional<AetherTestGateway> gateway() {
            return Optional.empty();
        }

        @Override
        public Optional<CassetteSession> cassette() {
            return Optional.of(tape.session());
        }

        @Override
        public Optional<AssertionError> swallowed() {
            return tape.swallowedFailure();
        }

        @Override
        public Throwable asItMayBeShown(Throwable failure) {
            return tape.session().recording() ? tape.session().withoutSecrets(failure) : failure;
        }

        @Override
        public void end() {
            current.end(tape);
        }
    }
}
