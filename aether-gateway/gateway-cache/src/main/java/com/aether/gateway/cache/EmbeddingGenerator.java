package com.aether.gateway.cache;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * F4.2 / F4.3: in-process embeddings for the semantic cache, with no
 * network hop per request. A sentence-transformers model exported to ONNX
 * is run by ONNX Runtime on tokens from the Hugging Face tokenizer, and
 * the token vectors are mean-pooled over the attention mask.
 *
 * <p>The gateway's model is all-MiniLM-L6-v2 (384 dimensions), built from
 * {@link EmbeddingModelFiles} so that only the pinned, checksum-verified
 * files are ever loaded. Constructing one loads the model; nothing is
 * downloaded or loaded later.
 *
 * <p>ADR-040: the pooling is done here, in plain Java. Spring AI's
 * {@code TransformersEmbeddingModel}, used until release 1.6, did the same
 * arithmetic through DJL's PyTorch engine, which made every first start
 * download a 440 MB native library that nothing could verify. The vectors
 * are the same to within float rounding (EmbeddingModelPinIntegrationTest).
 */
public class EmbeddingGenerator implements Embedder {

    private static final String HIDDEN_STATE = "last_hidden_state";

    static {
        useTheTokenizerLibraryThatShipsInTheJar();
    }

    private final HuggingFaceTokenizer tokenizer;
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final Set<String> inputNames;

    /**
     * The model this release pins, kept in {@code resourceCacheDirectory}
     * and downloaded there from its pinned source when it is not there yet.
     */
    public EmbeddingGenerator(String resourceCacheDirectory) {
        this(pinnedFilesKeptIn(resourceCacheDirectory));
    }

    public EmbeddingGenerator(EmbeddingModelFiles files) {
        this(files.model(), files.tokenizer());
    }

    /**
     * Any sentence-transformers ONNX model and its {@code tokenizer.json}.
     * Nothing is verified here: the gateway goes through
     * {@link EmbeddingModelFiles}, and only experiments comparing other
     * models call this directly.
     */
    public EmbeddingGenerator(byte[] onnxModel, byte[] tokenizerJson) {
        try {
            this.tokenizer = HuggingFaceTokenizer.newInstance(new ByteArrayInputStream(tokenizerJson), Map.of());
            this.environment = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                this.session = environment.createSession(onnxModel, options);
            }
            this.inputNames = session.getInputNames();
            if (!session.getOutputNames().contains(HIDDEN_STATE)) {
                throw new IllegalStateException(
                        "The model has no " + HIDDEN_STATE + " output; its outputs are " + session.getOutputNames());
            }
        } catch (IOException | OrtException | RuntimeException | LinkageError e) {
            throw new IllegalStateException("Failed to initialize the embedding model", e);
        }
    }

    /** Runs the model once, so the first real request does not pay for it. */
    public void warmUp() {
        embed("warm up");
    }

    @Override
    public float[] embed(String text) {
        Encoding encoding = tokenizer.batchEncode(List.of(text))[0];
        long[] attentionMask = encoding.getAttentionMask();
        Map<String, long[]> offered = Map.of(
                "input_ids", encoding.getIds(),
                "attention_mask", attentionMask,
                "token_type_ids", encoding.getTypeIds());
        Map<String, OnnxTensor> inputs = new HashMap<>();
        try {
            for (Map.Entry<String, long[]> input : offered.entrySet()) {
                if (inputNames.contains(input.getKey())) {
                    inputs.put(input.getKey(), OnnxTensor.createTensor(environment, new long[][] {input.getValue()}));
                }
            }
            try (OrtSession.Result result = session.run(inputs)) {
                float[][][] tokenVectors = (float[][][]) result.get(HIDDEN_STATE).orElseThrow().getValue();
                return meanPool(tokenVectors[0], attentionMask);
            }
        } catch (OrtException e) {
            throw new IllegalStateException("The embedding model failed on a prompt", e);
        } finally {
            inputs.values().forEach(OnnxTensor::close);
        }
    }

    /**
     * The mean of the token vectors the attention mask keeps, which is how
     * sentence-transformers turns per-token output into one sentence
     * vector. A prompt with no kept token pools to all zeros.
     */
    static float[] meanPool(float[][] tokenVectors, long[] attentionMask) {
        float[] pooled = new float[tokenVectors[0].length];
        float kept = 0;
        for (int token = 0; token < tokenVectors.length; token++) {
            if (attentionMask[token] == 0) {
                continue;
            }
            kept += 1;
            for (int dimension = 0; dimension < pooled.length; dimension++) {
                pooled[dimension] += tokenVectors[token][dimension];
            }
        }
        float divisor = Math.max(kept, 1e-9f);
        for (int dimension = 0; dimension < pooled.length; dimension++) {
            pooled[dimension] /= divisor;
        }
        return pooled;
    }

    private static EmbeddingModelFiles pinnedFilesKeptIn(String resourceCacheDirectory) {
        try {
            return EmbeddingModelFiles.load(
                    EmbeddingModelManifest.pinned(),
                    new EmbeddingModelFiles.Download(
                            Path.of(resourceCacheDirectory), Optional.empty(), RetryingModelResource.RetryPolicy.DEFAULT));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialize the embedding model", e);
        }
    }

    /**
     * DJL's tokenizer has its native library for CPUs inside its jar. On a
     * host with a GPU it would instead download a CUDA build at first use;
     * tokenizing a prompt gains nothing from one, and the gateway must not
     * fetch code it cannot verify. An operator's own RUST_FLAVOR wins.
     */
    private static void useTheTokenizerLibraryThatShipsInTheJar() {
        if (System.getenv("RUST_FLAVOR") == null && System.getProperty("RUST_FLAVOR") == null) {
            System.setProperty("RUST_FLAVOR", "cpu");
        }
    }
}
