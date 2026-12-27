package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.eval.JudgeVerdict;

/** Asks a judge model (any route alias, so any provider) whether an output satisfies a rubric. */
@FunctionalInterface
public interface JudgePort {

    JudgeVerdict judge(String judgeModel, String rubric, String output);
}
