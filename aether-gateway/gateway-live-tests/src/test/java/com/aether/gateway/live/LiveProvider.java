package com.aether.gateway.live;

import com.aether.gateway.core.port.ProviderAdapter;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/**
 * One provider type the suite can verify. {@code requiredEnv} is what must
 * be set for it to run at all; {@code optionalSecretEnv} is read when set
 * and is just as secret. {@code defaultEmbeddingModel} is null when the
 * provider has no embedding model that works without account-specific
 * setup, so its embeddings check waits for one to be named.
 * {@code mockable} says mock-provider can stand in for it in a dry run,
 * which it can for anything that speaks the OpenAI wire format.
 */
record LiveProvider(String id, List<String> requiredEnv, List<String> optionalSecretEnv, String defaultModel,
                    boolean embeddings, String defaultEmbeddingModel, boolean mockable,
                    BiFunction<LiveEnv, GuardedHttp, ProviderAdapter> adapter) {

    LiveProvider {
        requiredEnv = List.copyOf(requiredEnv);
        optionalSecretEnv = List.copyOf(optionalSecretEnv);
    }

    String adapterName() {
        return "live-" + id;
    }

    String envPrefix() {
        return LiveEnv.PREFIX + id.toUpperCase(Locale.ROOT).replace('-', '_');
    }

    String modelEnv() {
        return envPrefix() + "_MODEL";
    }

    String embeddingModelEnv() {
        return envPrefix() + "_EMBEDDING_MODEL";
    }

    List<String> secretEnv() {
        return Stream.concat(requiredEnv.stream(), optionalSecretEnv.stream()).toList();
    }

    LiveTarget resolve(LiveEnv env, GuardedHttp http) {
        List<String> missing = requiredEnv.stream().filter(name -> env.get(name).isEmpty()).toList();
        if (!missing.isEmpty()) {
            return new LiveTarget.NotConfigured(missing);
        }
        Optional<String> embeddingModel = embeddings
                ? env.get(embeddingModelEnv()).or(() -> Optional.ofNullable(defaultEmbeddingModel))
                : Optional.empty();
        return new LiveTarget.Ready(adapter.apply(env, http), env.get(modelEnv(), defaultModel), embeddingModel);
    }
}
