package com.example.support;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.spring.AetherCassette;
import com.aether.gateway.testkit.spring.AetherSpringTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Answers replayed from src/test/resources/aether-cassettes. They were
 * recorded from the providers in routing.yaml, which are echo providers,
 * so anyone can record them again without a key:
 * {@code AETHER_TESTKIT_MODE=record ./gradlew test --tests '*SupportReplayTest'}.
 */
@SpringBootTest
@AetherSpringTest
@AetherCassette
class SupportReplayTest {

    @Autowired
    SupportAssistant assistant;

    @Test
    void anAnswer(AetherTestGateway gateway) {
        SupportAnswer answer = assistant.answer("Where is my order A-1001?");

        assertThat(answer.answer()).isEqualTo("Echo: Where is my order A-1001?");
        assertThat(answer.estimatedCostUsd()).isPresent();
        assertThatAether(gateway).usedProvider("primary");
    }

    @Test
    void aStreamedAnswer() {
        StringBuilder streamed = new StringBuilder();

        assistant.stream("Are you there?", streamed::append);

        assertThat(streamed).hasToString("Echo: Are you there?");
    }
}
