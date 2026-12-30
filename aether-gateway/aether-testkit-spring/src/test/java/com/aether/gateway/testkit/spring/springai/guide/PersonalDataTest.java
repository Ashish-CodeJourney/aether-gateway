package com.aether.gateway.testkit.spring.springai.guide;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.AetherCassette;
import com.aether.gateway.testkit.spring.SpringAiCassettes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@SpringAiCassettes
class PersonalDataTest {

    @Autowired OrderAssistant assistant;

    @Test
    @AetherCassette(maskPersonalData = false)
    void findsTheOwnerOfAnAddress() {
        assertThat(assistant.ask("Who owns bob@example.com?")).isEqualTo("Nobody: bob@example.com is an example.");
    }
}
