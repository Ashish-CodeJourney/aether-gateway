package com.aether.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pins the embedding model. Every vector already stored in a deployment's
 * cache index was produced by all-MiniLM-L6-v2 with mean pooling; a
 * different model, tokenizer or pooling would make those entries
 * unreachable (or, worse, wrongly reachable) without any error. A change
 * that moves these numbers needs a migration plan for existing indexes,
 * not a new expected value.
 */
class EmbeddingModelPinIntegrationTest {

    private static final String PROMPT = "What is the capital of France?";
    private static final String PARAPHRASE = "Can you tell me France's capital city?";

    private static EmbeddingGenerator generator;

    @BeforeAll
    static void loadTheModel() throws IOException {
        Path cacheDir = Path.of(System.getProperty("java.io.tmpdir"), "aether-onnx-cache-test");
        Files.createDirectories(cacheDir);
        generator = new EmbeddingGenerator(cacheDir.toString());
    }

    @Test
    void anEmbeddingHas384Dimensions() {
        assertThat(generator.embed(PROMPT)).hasSize(384);
    }

    @Test
    void aKnownPromptHasItsKnownEmbedding() {
        float[] embedding = generator.embed(PROMPT);

        assertThat(java.util.Arrays.copyOf(embedding, 8)).containsExactly(
                new float[] {0.45442718f, 0.19969496f, -0.021561092f, -0.027033849f,
                        0.14206964f, -0.31649163f, 0.06752361f, 0.025914427f},
                within(1e-5f));
        assertThat(norm(embedding)).isCloseTo(5.538545, within(1e-4));
    }

    @Test
    void aKnownParaphraseKeepsItsKnownSimilarity() {
        double similarity = cosine(generator.embed(PROMPT), generator.embed(PARAPHRASE));

        assertThat(similarity).isCloseTo(0.9076003, within(1e-5));
    }

    @Test
    void theSameTextAlwaysHasTheSameEmbedding() {
        assertThat(generator.embed(PARAPHRASE)).containsExactly(generator.embed(PARAPHRASE));
    }

    private static double norm(float[] vector) {
        return Math.sqrt(dot(vector, vector));
    }

    private static double cosine(float[] a, float[] b) {
        return dot(a, b) / (norm(a) * norm(b));
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += (double) a[i] * b[i];
        }
        return sum;
    }
}
