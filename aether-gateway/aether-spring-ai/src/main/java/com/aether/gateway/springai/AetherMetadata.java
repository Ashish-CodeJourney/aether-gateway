package com.aether.gateway.springai;

/**
 * Keys of the routing details {@link AetherChatModel} and
 * {@link AetherEmbeddingModel} add to a response's metadata, next to the
 * usage, model and id Spring AI already has a place for.
 */
public final class AetherMetadata {

    /** {@code String}: the name of the provider in routing.yaml that served the call. */
    public static final String PROVIDER = "aether.provider";

    /**
     * {@code Integer}: how many calls were made to providers for the
     * request, on every provider tried: retries and failovers included
     * (1 when the first provider answered at once).
     */
    public static final String ATTEMPTS = "aether.attempts";

    /** {@code List<String>}: every provider tried for the call, in order; the last one served it. */
    public static final String FAILOVER_CHAIN = "aether.failover-chain";

    private AetherMetadata() {
    }
}
