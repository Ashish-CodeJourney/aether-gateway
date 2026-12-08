package com.aether.gateway.providers.mock;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class MockProviderBatchTest {

    @Test
    void theMockProviderOffersTheOpenAiBatchApiUnderItsV1Prefix() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
                    .setBody("{\"id\":\"batch_1\",\"status\":\"completed\",\"request_counts\":{\"total\":1,\"completed\":1,\"failed\":0}}"));
            var adapter = new MockProviderAdapter("mock-primary", server.url("/").toString().replaceAll("/$", ""),
                    RestClient.builder(), WebClient.builder());

            var batch = adapter.batches().orElseThrow().retrieve("batch_1");

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getPath()).isEqualTo("/v1/batches/batch_1");
            assertThat(batch.status()).isEqualTo("completed");
        }
    }
}
