package com.aether.gateway.springai;

import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.model.SpringAIModelProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers Spring AI's models on the use cases the Aether starter (or a
 * test) provides. The starter is named, not referenced: this module does
 * not depend on it, and any bean of the three use-case ports will do.
 *
 * <p>{@code spring.ai.model.chat} and {@code spring.ai.model.embedding}
 * are Spring AI's own switches between model implementations; each bean
 * here is on unless its switch names another one.
 */
@AutoConfiguration(
        afterName = "com.aether.gateway.starter.AetherAutoConfiguration",
        beforeName = "org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration")
@ConditionalOnClass(ChatModel.class)
@EnableConfigurationProperties(AetherSpringAiProperties.class)
public class AetherSpringAiAutoConfiguration {

    static final String MODEL_NAME = "aether";

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({ChatCompletionUseCase.class, ChatStreamUseCase.class})
    @ConditionalOnProperty(name = SpringAIModelProperties.CHAT_MODEL, havingValue = MODEL_NAME, matchIfMissing = true)
    public AetherChatModel aetherChatModel(
            ChatCompletionUseCase chat, ChatStreamUseCase stream, AetherSpringAiProperties properties,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        AetherSpringAiProperties.ChatDefaults defaults = properties.chat().options();
        return AetherChatModel.builder()
                .chat(chat)
                .stream(stream)
                .defaultOptions(AetherChatOptions.builder()
                        .model(defaults.model())
                        .temperature(defaults.temperature())
                        .topP(defaults.topP())
                        .topK(defaults.topK())
                        .maxTokens(defaults.maxTokens())
                        .stopSequences(defaults.stopSequences())
                        .seed(defaults.seed())
                        .frequencyPenalty(defaults.frequencyPenalty())
                        .presencePenalty(defaults.presencePenalty())
                        .parallelToolCalls(defaults.parallelToolCalls())
                        .strictParameters(defaults.strictParameters())
                        .build())
                .observationRegistry(observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP))
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(EmbeddingUseCase.class)
    @ConditionalOnProperty(name = SpringAIModelProperties.EMBEDDING_MODEL, havingValue = MODEL_NAME, matchIfMissing = true)
    public AetherEmbeddingModel aetherEmbeddingModel(
            EmbeddingUseCase embeddings, AetherSpringAiProperties properties, ObjectProvider<ObservationRegistry> observationRegistry) {
        AetherSpringAiProperties.EmbeddingDefaults defaults = properties.embedding().options();
        return AetherEmbeddingModel.builder()
                .embeddings(embeddings)
                .defaultOptions(EmbeddingOptions.builder().model(defaults.model()).dimensions(defaults.dimensions()).build())
                .observationRegistry(observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP))
                .build();
    }
}
