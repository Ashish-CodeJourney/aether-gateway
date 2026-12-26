package com.aether.gateway.live;

import com.aether.gateway.core.port.ProviderAdapter;

import java.util.List;
import java.util.Optional;

/** What the environment makes of one provider: an adapter ready to be called, or the variables it still needs. */
sealed interface LiveTarget {

    record Ready(ProviderAdapter adapter, String model, Optional<String> embeddingModel) implements LiveTarget {
    }

    record NotConfigured(List<String> missingEnv) implements LiveTarget {
        public NotConfigured {
            missingEnv = List.copyOf(missingEnv);
        }
    }
}
