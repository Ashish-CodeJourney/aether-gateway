package com.example.support;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole application: the HTTP endpoints, the starter's own router and
 * the application's routing.yaml and cost-model.yaml, with scripted mocks
 * in place of the providers. The tests share one application, so the
 * mocks are reset after each, and the circuit breakers are set never to
 * see enough calls to open.
 */
@SpringBootTest(properties = {
        "aether.routing.circuit-breaker.window=1000",
        "aether.routing.circuit-breaker.minimum-calls=1000"})
@AutoConfigureMockMvc
@Import(MockProviders.class)
class SupportApiTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockProviders providers;

    @Autowired
    JsonMapper json;

    @AfterEach
    void forgetTheScripts() {
        providers.reset();
    }

    @Test
    void answersAQuestionWithTheProviderUsageAndCostOfTheAnswer() {
        providers.named("primary").alwaysReplies(Reply.text("You can return any item within 30 days.").usage(1_000, 500));

        assertThat(ask("/support/answers", "What is your return policy?"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {
                          "answer": "You can return any item within 30 days.",
                          "provider": "primary",
                          "model": "echo",
                          "llmCalls": 1,
                          "toolsUsed": [],
                          "usage": {"promptTokens": 1000, "completionTokens": 500, "totalTokens": 1500},
                          "estimatedCostUsd": 0.00125
                        }
                        """);
    }

    @Test
    void answersFromTheFallbackInRoutingYamlWhenThePrimaryIsDown() {
        providers.named("primary").alwaysFails(Failure.serviceUnavailable());
        providers.named("fallback").alwaysReplies("Our stores open at 9am.");

        assertThat(ask("/support/answers", "When do you open?"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"answer": "Our stores open at 9am.", "provider": "fallback"}
                        """);
        assertThat(providers.named("primary").callCount()).isEqualTo(2);
    }

    @Test
    void looksUpAnOrderTheCustomerAsksAbout() {
        providers.named("primary").when(anyRequest())
                .thenToolCall("lookup_order", "{\"orderId\":\"A-1001\"}")
                .thenReply("Order A-1001 has shipped with DHL.");

        assertThat(ask("/support/answers", "Where is my order A-1001?"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"answer": "Order A-1001 has shipped with DHL.", "llmCalls": 2, "toolsUsed": ["lookup_order"]}
                        """);
        assertThat(providers.named("primary").lastRequest().messages().getLast().content()).contains("\"status\":\"SHIPPED\"");
    }

    @Test
    void streamsTheAnswerAsServerSentEventsAndEndsWithASummary() {
        providers.named("primary").alwaysReplies(
                Reply.text("Your parcel is on its way.").usage(1_000, 500).streamedAs(Streaming.byWord()));

        MvcTestResult result = ask("/support/answers/stream", "Where is my parcel?");

        assertThat(result).hasStatusOk().hasContentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM);
        assertThat(result).bodyText()
                .contains("event:delta\ndata:{\"text\":\"Your \"}\n\n")
                .contains("event:delta\ndata:{\"text\":\"way.\"}\n\n")
                .containsSubsequence("event:delta", "event:summary")
                .contains("\"answer\":\"Your parcel is on its way.\"", "\"provider\":\"primary\"", "\"totalTokens\":1500");
    }

    @Test
    void endsAStreamWithAnErrorEventWhenEveryProviderIsDown() {
        providers.named("primary").alwaysFails(Failure.serviceUnavailable());
        providers.named("fallback").alwaysFails(Failure.serviceUnavailable());

        assertThat(ask("/support/answers/stream", "Anyone there?")).hasStatusOk().bodyText()
                .contains("event:error")
                .doesNotContain("event:delta", "event:summary");
    }

    @Test
    void answers503WhenEveryProviderIsDown() {
        providers.named("primary").alwaysFails(Failure.serviceUnavailable());
        providers.named("fallback").alwaysFails(Failure.serviceUnavailable());

        assertThat(ask("/support/answers", "Anyone there?"))
                .hasStatus(503)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"status": 503, "title": "Assistant unavailable"}
                        """);
    }

    @Test
    void rejectsABlankQuestion() {
        assertThat(ask("/support/answers", " ")).hasStatus(400);
        assertThat(providers.named("primary").callCount()).isZero();
    }

    @Test
    void writesAnUnknownCostAsNull() {
        SupportAnswer unpriced = new SupportAnswer("Hi!", "primary", "unlisted-model", 1, List.of(), TokenUsage.NONE, Optional.empty());

        assertThat(json.writeValueAsString(unpriced)).contains("\"estimatedCostUsd\":null");
    }

    private MvcTestResult ask(String path, String question) {
        return mvc.post().uri(path).contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"%s\"}".formatted(question))
                .exchange(Duration.ofSeconds(10));
    }
}
