package com.aether.gateway.springai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * The options of a call that names none of its own. Every one is
 * optional; {@code model} is an Aether route alias.
 */
@ConfigurationProperties("aether.spring-ai")
public record AetherSpringAiProperties(@DefaultValue Chat chat, @DefaultValue Embedding embedding) {

    public record Chat(@DefaultValue ChatDefaults options) {
    }

    public record ChatDefaults(
            String model, Double temperature, Double topP, Integer topK, Integer maxTokens, List<String> stopSequences, Long seed,
            Double frequencyPenalty, Double presencePenalty, Boolean parallelToolCalls, Boolean strictParameters) {

        @ConstructorBinding
        public ChatDefaults {
        }

        public ChatDefaults(
                String model, Double temperature, Double topP, Integer topK, Integer maxTokens, List<String> stopSequences, Long seed) {
            this(model, temperature, topP, topK, maxTokens, stopSequences, seed, null, null, null, null);
        }
    }

    public record Embedding(@DefaultValue EmbeddingDefaults options) {
    }

    public record EmbeddingDefaults(String model, Integer dimensions) {
    }
}
