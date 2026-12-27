package com.aether.gateway.proxy.config;

import com.aether.gateway.cache.ManagedEmbeddingModel;
import com.aether.gateway.cache.ManagedEmbeddingModel.State;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * ADR-040: whether the semantic cache has its embedding model, for
 * operators. The state is a health detail, shown by the
 * {@code semantic-cache} health group ({@code GET
 * /actuator/health/semantic-cache}), and the metric
 * {@code aether_gateway_semantic_cache_state}.
 *
 * <p>The health status itself is always UP: a gateway without the model
 * serves every request, so it must stay in rotation. Why the model is
 * missing is in the log only, since health is readable without a key and
 * the cause can name internal hosts and paths. Lite mode has no model and
 * reports {@code disabled}.
 */
@Component("semanticCache")
public class SemanticCacheStatus implements HealthIndicator, MeterBinder {

    private final ManagedEmbeddingModel model;

    public SemanticCacheStatus(ObjectProvider<ManagedEmbeddingModel> model) {
        this.model = model.getIfAvailable(ManagedEmbeddingModel::disabled);
    }

    @Override
    public Health health() {
        State state = model.status().state();
        Health.Builder health = Health.up()
                .withDetail("state", name(state))
                .withDetail("semanticMatching", state == State.READY);
        if (state == State.UNAVAILABLE || state == State.REFUSED) {
            health.withDetail("retrying", state == State.UNAVAILABLE);
        }
        return health.build();
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (State state : State.values()) {
            registry.gauge("aether_gateway_semantic_cache_state", Tags.of("state", name(state)), model,
                    current -> current.status().state() == state ? 1.0 : 0.0);
        }
    }

    private static String name(State state) {
        return state.name().toLowerCase(Locale.ROOT);
    }
}
