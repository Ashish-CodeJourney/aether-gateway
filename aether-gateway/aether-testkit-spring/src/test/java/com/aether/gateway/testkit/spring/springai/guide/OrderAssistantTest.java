package com.aether.gateway.testkit.spring.springai.guide;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.SpringAiCassettes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@SpringAiCassettes
class OrderAssistantTest {

    @Autowired OrderAssistant assistant;   // uses ChatClient, with tools

    @Test
    void cancelsAnOrder() {
        assertThat(assistant.ask("Cancel order 42")).contains("cancelled");
    }
}
