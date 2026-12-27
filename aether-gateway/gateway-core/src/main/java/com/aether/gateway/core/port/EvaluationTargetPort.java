package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.eval.CaseResponse;

import java.util.Map;

/** Sends one evaluation case through the gateway's normal chat-completion path. */
@FunctionalInterface
public interface EvaluationTargetPort {

    CaseResponse complete(String promptName, int version, String model, Map<String, String> variables);
}
