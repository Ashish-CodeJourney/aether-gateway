package com.aether.gateway.admin.web;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import com.aether.gateway.core.domain.eval.EvalCase;
import com.aether.gateway.core.domain.eval.EvaluationSuite;
import com.aether.gateway.core.domain.eval.Expectation;

import java.util.List;
import java.util.Map;

/** Issue #30: {@code PUT/GET /admin/prompts/{name}/evaluation}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record EvaluationSuiteDto(Boolean gateRequired, List<CaseDto> cases) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record CaseDto(String name, Map<String, String> variables, ExpectDto expect) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ExpectDto(String type, String value) {
    }

    static EvaluationSuiteDto from(EvaluationSuite suite) {
        return new EvaluationSuiteDto(suite.gateRequired(), suite.cases().stream()
                .map(c -> new CaseDto(c.name(), c.variables(), new ExpectDto(c.expectation().type(), c.expectation().value())))
                .toList());
    }

    EvaluationSuite toDomain(String promptName) {
        List<EvalCase> domainCases = (cases == null ? List.<CaseDto>of() : cases).stream()
                .map(c -> {
                    if (c.expect() == null) {
                        throw new IllegalArgumentException("evaluation case '" + c.name() + "' needs an expect block");
                    }
                    return new EvalCase(c.name(), c.variables(), Expectation.of(c.expect().type(), c.expect().value()));
                })
                .toList();
        return new EvaluationSuite(promptName, domainCases, Boolean.TRUE.equals(gateRequired));
    }
}
