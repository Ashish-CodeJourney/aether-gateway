package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.provider.ProviderProblem;

import java.util.List;

/** Issue #198: driving port behind the provider problems shown by {@code GET /admin/providers/health}. */
public interface ProviderProblemsUseCase {

    /** The problems of the providers in the routing policy now in force, as they stand at this moment. */
    List<ProviderProblem> providerProblems();
}
