package com.aether.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EmbeddingGeneratorPoolingTest {

    @Test
    void aSentenceVectorIsTheMeanOfItsTokenVectors() {
        float[][] tokens = {{1f, 10f}, {3f, 20f}, {5f, 60f}};

        assertThat(EmbeddingGenerator.meanPool(tokens, new long[] {1, 1, 1})).containsExactly(3f, 30f);
    }

    @Test
    void tokensTheAttentionMaskDropsDoNotCount() {
        float[][] tokens = {{1f, 10f}, {3f, 20f}, {500f, 600f}};

        assertThat(EmbeddingGenerator.meanPool(tokens, new long[] {1, 1, 0})).containsExactly(2f, 15f);
    }

    @Test
    void aPromptWithNoKeptTokenPoolsToZerosRatherThanDividingByZero() {
        float[][] tokens = {{0f, 0f}, {0f, 0f}};

        assertThat(EmbeddingGenerator.meanPool(tokens, new long[] {0, 0})).containsExactly(0f, 0f);
    }
}
