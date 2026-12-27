package com.example.support;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * The whole application with the TestKit gateway in place of the starter's
 * router. The gateway is a bean of the use-case types the assistant
 * injects, so declaring it is enough: the starter's own beans of those
 * types back off, and routing.yaml is not read. The routes are the ones
 * built here; to test the application's own routing file, see
 * {@link SupportApiTest}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SupportApiOnTestGatewayTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class TestGateway {

        @Bean
        AetherTestGateway gateway() {
            return AetherTestGateway.builder()
                    .providers(MockLlm.named("primary"), MockLlm.named("fallback"))
                    .route("support", "primary", "fallback")
                    .maxRetriesPerProvider(1)
                    .build();
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    AetherTestGateway gateway;

    @Test
    void answersFromTheFallbackWhenThePrimaryIsDown() {
        gateway.mock("primary").alwaysFails(Failure.serviceUnavailable());
        gateway.mock("fallback").alwaysReplies("Our stores open at 9am.");

        assertThat(ask("/support/answers", "When do you open?"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"answer": "Our stores open at 9am.", "provider": "fallback"}
                        """);
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }

    @Test
    void streamsThroughTheTestGatewayToo() {
        gateway.mock("primary").alwaysReplies(Reply.text("Your parcel is on its way.").streamedAs(Streaming.byWord()));

        assertThat(ask("/support/answers/stream", "Where is my parcel?")).hasStatusOk().bodyText()
                .contains("event:delta\ndata:{\"text\":\"Your \"}\n\n")
                .contains("\"answer\":\"Your parcel is on its way.\"", "\"provider\":\"primary\"");
        assertThatAether(gateway).usedProvider("primary").madeNoExternalProviderCalls();
    }

    private MvcTestResult ask(String path, String question) {
        return mvc.post().uri(path).contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"%s\"}".formatted(question))
                .exchange(Duration.ofSeconds(10));
    }
}
