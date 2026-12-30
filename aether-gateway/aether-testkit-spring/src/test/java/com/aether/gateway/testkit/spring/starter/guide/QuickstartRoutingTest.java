package com.aether.gateway.testkit.spring.starter.guide;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.AetherSpringTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** The quickstart's test, on the quickstart's own routing file. */
@SpringBootTest(properties = "aether.routing.location=classpath:routing-quickstart.yaml")
@AetherSpringTest
class QuickstartRoutingTest {

    @Autowired SupportAssistant assistant;

    @Test
    void thePrimaryIsTriedTwiceAndTheFallbackAnswers(
            AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("We open at 9am.");

        assertThat(assistant.answer("When do you open?")).isEqualTo("We open at 9am.");
        assertThatAether(gateway).attempted("primary", "primary", "fallback").failedOverFrom("primary").to("fallback");
    }
}
