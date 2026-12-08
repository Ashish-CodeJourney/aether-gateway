package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.eval.EvalRun;
import com.aether.gateway.core.domain.eval.EvaluationSuite;

import java.util.List;
import java.util.Optional;

/** Issue #30: golden-case suites per prompt, and the stored results of every evaluation run. */
public interface EvaluationStorePort {

    void saveSuite(EvaluationSuite suite);

    Optional<EvaluationSuite> findSuite(String promptName);

    void saveRun(EvalRun run);

    Optional<EvalRun> findRun(String id);

    /** Runs of one prompt version, newest first. */
    List<EvalRun> runs(String promptName, int version);
}
