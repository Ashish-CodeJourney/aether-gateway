package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ProviderBreakerStatus;

import java.util.List;
import java.util.Optional;

/** Reports circuit breaker state per provider and model, as served by GET /admin/providers/{name}/breaker. */
public interface BreakerStatusUseCase {
    List<ProviderBreakerStatus> allStatuses();

    Optional<ProviderBreakerStatus> statusFor(String provider);
}
