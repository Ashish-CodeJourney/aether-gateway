package com.aether.gateway.cache;

/**
 * Downloads the embedding model, its tokenizer and DJL's PyTorch native
 * library ahead of the tests, so CI can retry that in a process of its
 * own: DJL fetches the native library without retrying, and only a new
 * JVM can try again. Run with
 * {@code ./gradlew :gateway-cache:warmModelCache -PmodelCacheDir=<dir>}.
 */
public final class ModelCacheWarmer {

    private ModelCacheWarmer() {
    }

    public static void main(String[] args) {
        new EmbeddingGenerator(args[0]).warmUp();
    }
}
