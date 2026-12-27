package com.aether.gateway.live;

import com.aether.gateway.core.port.ProviderAdapter;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * One provider type the suite can verify. {@code requiredEnv} is what must
 * be set for it to run at all; {@code secretEnv} names the variables that
 * hold credentials, required or optional, which are scrubbed from every
 * result and reach the workflow only from repository secrets. The two
 * differ for a provider that needs no credential: Ollama requires the
 * address of a server and has no secret. {@code defaultEmbeddingModel} is
 * null when the provider has no embedding model that works without
 * account-specific setup, so its embeddings check waits for one to be
 * named. {@code mockable} says mock-provider can stand in for it in a dry
 * run, which it can for anything that speaks the OpenAI wire format.
 * {@code forcedToolChoice} says the provider can be made to call a tool;
 * where it cannot, the tool-call check asks for the tool in the prompt and
 * leaves the choice to the model.
 */
record LiveProvider(String id, List<String> requiredEnv, List<String> secretEnv, String defaultModel,
                    boolean embeddings, String defaultEmbeddingModel, boolean mockable, boolean forcedToolChoice,
                    BiFunction<LiveEnv, GuardedHttp, ProviderAdapter> adapter) {

    LiveProvider {
        requiredEnv = List.copyOf(requiredEnv);
        secretEnv = List.copyOf(secretEnv);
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
