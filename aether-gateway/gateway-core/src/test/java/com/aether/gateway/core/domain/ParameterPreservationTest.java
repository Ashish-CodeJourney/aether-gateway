package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.canary.Canary;
import com.aether.gateway.core.domain.optimise.OptimisationSettings;
import com.aether.gateway.core.domain.optimise.PromptOptimiser;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.pii.PiiScreening;
import com.aether.gateway.core.domain.pii.PiiShield;
import com.aether.gateway.core.domain.policy.ForcedParameters;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Everything that rewrites a request on its way to a provider keeps the parameters the caller asked for. */
class ParameterPreservationTest {

    private static final GenerationOptions OPTIONS = new GenerationOptions(100, List.of("END"), 0.9, 40, 7L)
            .withFrequencyPenalty(0.5).withPresencePenalty(-0.5).withLogitBias(Map.of("50256", -100))
            .withParallelToolCalls(false).withStrict(true);

    private static final ChatCompletionRequest REQUEST = new ChatCompletionRequest("m",
            List.of(new ChatMessage("user", "write  to jane@example.com")), false, 0.3, List.of("{\"type\":\"function\"}"), "auto",
            new ThinkingConfig(2048), OPTIONS, new ResponseFormat.JsonObject());

    @Test
    void personalDataRedactionKeepsParametersThinkingAndResponseFormat() {
        var screened = (PiiScreening.Passed<ChatCompletionRequest>) PiiShield.screen(REQUEST, PiiPolicy.of(PiiMode.REDACT));

        assertThat(screened.request().messages()).isNotEqualTo(REQUEST.messages());
        assertThat(screened.request().options()).isEqualTo(OPTIONS);
        assertThat(screened.request().thinking()).isEqualTo(REQUEST.thinking());
        assertThat(screened.request().responseFormat()).isEqualTo(REQUEST.responseFormat());
    }

    @Test
    void aForcedMaxTokensReplacesOnlyMaxTokens() {
        assertThat(REQUEST.withForced(new ForcedParameters(null, 5, null)).options()).isEqualTo(OPTIONS.withMaxTokens(5));
    }

    @Test
    void anOutputCapAddsOnlyMaxTokens() {
        var uncapped = REQUEST.withOptions(OPTIONS.withMaxTokens(null));

        var optimised = new PromptOptimiser(tool -> tool).optimise(uncapped, new OptimisationSettings(100, true, false, null));

        assertThat(optimised.request().options()).isEqualTo(OPTIONS);
    }

    @Test
    void aCanaryTokenChangesOnlyTheMessages() {
        assertThat(Canary.random().injectInto(REQUEST).options()).isEqualTo(OPTIONS);
    }
}
