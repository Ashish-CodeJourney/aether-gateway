package com.aether.gateway.cache;

/**
 * Downloads the pinned embedding model and its tokenizer ahead of the
 * tests, verified against embedding-model.lock, so CI can retry the
 * download in a process of its own. Run with
 * {@code ./gradlew :gateway-cache:warmModelCache -PmodelCacheDir=<dir>}.
 */
public final class ModelCacheWarmer {

    private ModelCacheWarmer() {
    }

    public static void main(String[] args) {
        new EmbeddingGenerator(args[0]).warmUp();
    }
}
