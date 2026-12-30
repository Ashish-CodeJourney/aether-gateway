package com.aether.gateway.testkit.spring.starter.guide;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.AetherCassette;
import com.aether.gateway.testkit.spring.AetherSpringTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@AetherSpringTest
class OutagesAndRecordingsTest {

    @Autowired SupportAssistant assistant;

    @Test
    void theUsualOutages(@AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        fallback.alwaysReplies("We open at 9am.");

        primary.alwaysFails(Failure.rateLimited());                      // 429
        primary.alwaysFails(Failure.timeout(Duration.ofSeconds(30)));    // on the virtual clock: the test does not wait
        primary.alwaysFails(Failure.connectionReset());

        assertThat(assistant.answer("When do you open?")).isEqualTo("We open at 9am.");
    }

    @Test
    @AetherCassette("support/opening-hours")
    void answersAsTheModelDid() {
        assertThat(assistant.answer("When do you open?")).contains("9");
    }
}
