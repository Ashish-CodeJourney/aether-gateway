package com.example.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** What a fresh checkout does with no key and no mock: the built-in echo provider answers. */
class KeylessProfilesTest {

    @Nested
    @SpringBootTest
    class Default {

        @Autowired
        SupportAssistant assistant;

        @Test
        void thePrimaryEchoProviderAnswers() {
            SupportAnswer answer = assistant.answer("Where is my order A-1001?");

            assertThat(answer.answer()).isEqualTo("Echo: Where is my order A-1001?");
            assertThat(answer.provider()).isEqualTo("primary");
            assertThat(answer.model()).isEqualTo("gpt-5-mini");
            assertThat(answer.estimatedCostUsd()).isPresent();
        }
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles("outage")
    class Outage {

        @Autowired
        SupportAssistant assistant;

        @Test
        void theFallbackAnswersBecauseThePrimaryRefusesConnections() {
            SupportAnswer answer = assistant.answer("Are you there?");

            assertThat(answer.answer()).isEqualTo("Echo: Are you there?");
            assertThat(answer.provider()).isEqualTo("fallback");
        }

        @Test
        void theFallbackStreamsTheAnswerToo() {
            StringBuilder streamed = new StringBuilder();

            SupportAnswer answer = assistant.stream("Are you there?", streamed::append);

            assertThat(streamed).hasToString("Echo: Are you there?");
            assertThat(answer.provider()).isEqualTo("fallback");
        }
    }
}
