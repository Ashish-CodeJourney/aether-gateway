package com.aether.gateway.cache;

/** Turns a prompt into the vector the semantic cache searches by. */
@FunctionalInterface
public interface Embedder {

    float[] embed(String text);
}
