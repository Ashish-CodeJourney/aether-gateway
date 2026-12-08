package com.aether.gateway.starter.sample;

import com.aether.gateway.core.port.CostModelPort;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = SampleApplication.class)
class SampleApplicationTest {

    private static final MockWebServer PRIMARY = new MockWebServer();
    private static final MockWebServer FALLBACK = new MockWebServer();

    @Autowired
    SampleApplication.Assistant assistant;

    @Autowired
    CostModelPort costModel;

    @DynamicPropertySource
    static void routing(DynamicPropertyRegistry registry) throws IOException {
        IntStream.range(0, 4).forEach(i -> PRIMARY.enqueue(new MockResponse().setResponseCode(503)));
        FALLBACK.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""
                {"id":"c-1","object":"chat.completion","created":1700000000,"model":"m2",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"hello from fallback"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":1,"completion_tokens":3,"total_tokens":4}}
                """));
        Path routing = Files.createTempFile("sample-routing-", ".yaml");
        Files.writeString(routing, """
                providers:
                  primary:
                    baseUrl: %s
                  fallback:
                    baseUrl: %s
                routes:
                  - alias: smart
                    chain:
                      - provider: primary
                        model: m1
                      - provider: fallback
                        model: m2
                """.formatted(baseUrl(PRIMARY), baseUrl(FALLBACK)));
        registry.add("aether.routing.location", () -> "file:" + routing);
    }

    @AfterAll
    static void stopServers() throws IOException {
        PRIMARY.close();
        FALLBACK.close();
    }

    @Test
    void answersFromTheFallbackProviderWhenThePrimaryIsDown() {
        assertThat(assistant.ask("hi")).isEqualTo("fallback: hello from fallback");
    }

    @Test
    void picksUpTheCostModelConfiguredInApplicationYml() {
        assertThat(costModel.pricingFor("echo", "echo-1")).isPresent();
    }

    private static String baseUrl(MockWebServer server) {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }
}
