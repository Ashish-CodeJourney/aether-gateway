package com.aether.gateway.registry.inmemory;

import com.aether.gateway.core.port.EvaluationStorePort;
import com.aether.gateway.registry.EvaluationStoreContract;

class InMemoryEvaluationStoreTest extends EvaluationStoreContract {

    private final InMemoryEvaluationStore store = new InMemoryEvaluationStore();

    @Override
    protected EvaluationStorePort store() {
        return store;
    }
}
