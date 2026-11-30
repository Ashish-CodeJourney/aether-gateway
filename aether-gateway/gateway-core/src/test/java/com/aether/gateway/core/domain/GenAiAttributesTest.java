package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GenAiAttributesTest {

    private static GenAiOperation operation() {
        return new GenAiOperation(
                "chat", "openai", "gpt-4o", "gpt-4o-2024-08-06",
                120, 45, List.of("stop"), 0.7, 256,
                new BigDecimal("0.0123"), "MISS", 2, List.of("anthropic", "openai"),
                "OK", 840, "hello", "hi there");
    }

    @Test
    void operationSpanCarriesTheGenAiSemanticConventionAttributes() {
        var attributes = GenAiAttributes.forOperation(operation(), false);

        assertThat(attributes)
                .containsEntry("gen_ai.operation.name", "chat")
                .containsEntry("gen_ai.provider.name", "openai")
                .containsEntry("gen_ai.system", "openai")
                .containsEntry("gen_ai.request.model", "gpt-4o")
                .containsEntry("gen_ai.response.model", "gpt-4o-2024-08-06")
                .containsEntry("gen_ai.usage.input_tokens", 120L)
                .containsEntry("gen_ai.usage.output_tokens", 45L)
                .containsEntry("gen_ai.response.finish_reasons", List.of("stop"))
                .containsEntry("gen_ai.request.temperature", 0.7)
                .containsEntry("gen_ai.request.max_tokens", 256L);
    }

    @Test
    void operationSpanCarriesAetherCostCacheAndFailoverAttributes() {
        var attributes = GenAiAttributes.forOperation(operation(), false);

        assertThat(attributes)
                .containsEntry("aether.cost_usd", 0.0123)
                .containsEntry("aether.cache.status", "MISS")
                .containsEntry("aether.failover.attempt_count", 2L)
                .containsEntry("aether.failover.chain", List.of("anthropic", "openai"))
                .containsEntry("aether.status", "OK");
    }

    @Test
    void contentIsOmittedUnlessCaptureIsEnabled() {
        assertThat(GenAiAttributes.forOperation(operation(), false))
                .doesNotContainKeys("gen_ai.input.messages", "gen_ai.output.messages");
        assertThat(GenAiAttributes.forOperation(operation(), true))
                .containsEntry("gen_ai.input.messages", "hello")
                .containsEntry("gen_ai.output.messages", "hi there");
    }

    @Test
    void absentOptionalValuesAreOmittedRatherThanEmittedAsBlanks() {
        var sparse = new GenAiOperation(
                "chat", null, "gpt-4o", null, 0, 0, List.of(), null, null,
                BigDecimal.ZERO, "BYPASS", 0, List.of(), "UNAUTHENTICATED", 3, null, null);

        assertThat(GenAiAttributes.forOperation(sparse, true))
                .doesNotContainKeys("gen_ai.provider.name", "gen_ai.system", "gen_ai.response.model",
                        "gen_ai.response.finish_reasons", "gen_ai.request.temperature", "gen_ai.request.max_tokens",
                        "aether.failover.chain", "gen_ai.input.messages", "gen_ai.output.messages");
    }

    @Test
    void attemptSpansNumberEachProviderAndMarkOnlyTheServingOneAsSuccessful() {
        var attempts = GenAiAttributes.forAttempts(operation());

        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(0))
                .containsEntry("gen_ai.provider.name", "anthropic")
                .containsEntry("gen_ai.request.model", "gpt-4o")
                .containsEntry("aether.failover.attempt", 1L)
                .containsEntry("aether.attempt.outcome", "failed_over");
        assertThat(attempts.get(1))
                .containsEntry("gen_ai.provider.name", "openai")
                .containsEntry("aether.failover.attempt", 2L)
                .containsEntry("aether.attempt.outcome", "served");
    }

    @Test
    void everyAttemptOfAFailedRequestIsMarkedFailed() {
        var failed = new GenAiOperation(
                "chat", null, "gpt-4o", null, 0, 0, List.of(), null, null,
                BigDecimal.ZERO, "MISS", 2, List.of("a", "b"), "FAILED", 10, null, null);

        assertThat(GenAiAttributes.forAttempts(failed))
                .extracting(a -> a.get("aether.attempt.outcome"))
                .containsExactly("failed_over", "failed");
    }
}
