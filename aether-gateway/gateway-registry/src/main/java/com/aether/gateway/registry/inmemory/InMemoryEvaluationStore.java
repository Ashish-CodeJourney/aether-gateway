package com.aether.gateway.registry.inmemory;

import com.aether.gateway.core.domain.eval.EvalRun;
import com.aether.gateway.core.domain.eval.EvaluationSuite;
import com.aether.gateway.core.port.EvaluationStorePort;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Issue #30: lite mode without a data directory; everything is lost on restart. */
public class InMemoryEvaluationStore implements EvaluationStorePort {

    private final Map<String, EvaluationSuite> suites = new ConcurrentHashMap<>();
    private final List<EvalRun> runs = new CopyOnWriteArrayList<>();

    @Override
    public void saveSuite(EvaluationSuite suite) {
        suites.put(suite.promptName(), suite);
    }

    @Override
    public Optional<EvaluationSuite> findSuite(String promptName) {
        return Optional.ofNullable(suites.get(promptName));
    }

    @Override
    public void saveRun(EvalRun run) {
        runs.addFirst(run);
    }

    @Override
    public Optional<EvalRun> findRun(String id) {
        return runs.stream().filter(r -> r.id().equals(id)).findFirst();
    }

    @Override
    public List<EvalRun> runs(String promptName, int version) {
        return runs.stream().filter(r -> r.promptName().equals(promptName) && r.version() == version).toList();
    }
}
