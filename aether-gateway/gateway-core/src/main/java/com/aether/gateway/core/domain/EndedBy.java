package com.aether.gateway.core.domain;

import java.util.Objects;

/**
 * The provider that ended a request, and the model it was called with:
 * the one that answered, or the one whose failure the request ended
 * with. It is what usage and cost are attributed to. The place of a
 * provider in a route or in a {@code failoverChain} does not tell: a
 * provider may be called out of the route's order, and a route may name
 * one provider twice with different models.
 *
 * @param provider the provider's name in routing.yaml
 * @param model the {@code model} of its chain member in routing.yaml, which prices are listed by;
 *     null when whoever built the response did not state it
 */
public record EndedBy(String provider, String model) {
    public EndedBy {
        Objects.requireNonNull(provider, "provider");
    }

    public static EndedBy of(ChainMember member) {
        return new EndedBy(member.provider(), member.model());
    }
}
