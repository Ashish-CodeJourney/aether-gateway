package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BedrockStreamExceptionsTest {

    @Test
    void mapsEachMidStreamExceptionTypeToAnHttpStatusAndRetryability() {
        var expectations = Map.of(
                "throttlingException", Map.entry(429, true),
                "validationException", Map.entry(400, false),
                "modelTimeoutException", Map.entry(408, true),
                "modelStreamErrorException", Map.entry(424, false),
                "serviceUnavailableException", Map.entry(503, true),
                "internalServerException", Map.entry(500, true));

        expectations.forEach((type, expected) -> {
            var failure = BedrockStreamExceptions.toFailure(type, "detail");
            assertThat(failure.httpStatus()).as(type).isEqualTo(expected.getKey());
            assertThat(failure.retryable()).as(type).isEqualTo(expected.getValue());
        });
    }

    @Test
    void rejectsANonPositiveDefaultMaxTokens() {
        assertThatThrownBy(() -> new BedrockSettings("b", "https://x", "us-east-1", null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new BedrockSettings("b", "https://x", "us-east-1", null, 1).defaultMaxTokens()).isEqualTo(1);
    }

    @Test
    void keepsABaseUrlPathPrefixInFrontOfTheModelPath() throws Exception {
        try (var server = new okhttp3.mockwebserver.MockWebServer()) {
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(500));
            var adapter = new BedrockAdapter(
                    new BedrockSettings("b", server.url("/proxy/").toString(), "us-east-1", AwsCredentialsProvider.fixed(new AwsCredentials("a", "s", null)), 10),
                    Clock.systemUTC(), org.springframework.web.client.RestClient.builder(),
                    org.springframework.web.reactive.function.client.WebClient.builder());

            adapter.invoke(new com.aether.gateway.core.domain.ChatCompletionRequest("m", java.util.List.of(new com.aether.gateway.core.domain.ChatMessage("user", "hi")), false));

            assertThat(server.takeRequest().getPath()).isEqualTo("/proxy/model/m/invoke");
        }
    }
}
