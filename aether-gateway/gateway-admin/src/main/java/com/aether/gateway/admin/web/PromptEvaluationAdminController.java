package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.eval.EvalRunRequest;
import com.aether.gateway.core.domain.eval.Evaluator;
import com.aether.gateway.core.port.EvaluationStorePort;
import com.aether.gateway.core.domain.eval.Expectation;
import com.aether.gateway.core.port.EvaluationTargetPort;
import com.aether.gateway.core.port.JudgePort;
import com.aether.gateway.core.port.PromptRegistryPort;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.time.InstantSource;
import java.util.UUID;

/** Issue #30: golden-case suites per prompt, evaluation runs over a prompt version, and their stored results. */
@RestController
public class PromptEvaluationAdminController {

    private final PromptRegistryPort prompts;
    private final EvaluationStorePort store;
    private final EvaluationTargetPort target;
    private final JudgePort judge;
    private final String defaultJudgeModel;
    private final InstantSource clock;
    private final Scheduler virtualThreadScheduler;

    public PromptEvaluationAdminController(PromptRegistryPort prompts, EvaluationStorePort store, EvaluationTargetPort target,
                                           JudgePort judge, @Value("${aether.evaluation.judge-model:}") String defaultJudgeModel,
                                           @Qualifier("gatewayClock") InstantSource gatewayClock, Scheduler virtualThreadScheduler) {
        this.prompts = prompts;
        this.store = store;
        this.target = target;
        this.judge = judge;
        this.defaultJudgeModel = defaultJudgeModel;
        this.clock = gatewayClock;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @PutMapping("/admin/prompts/{name}/evaluation")
    public Mono<ResponseEntity<Object>> saveSuite(@PathVariable("name") String name, @RequestBody EvaluationSuiteDto request) {
        return Mono.fromCallable(() -> {
                    var suite = request.toDomain(name);
                    store.saveSuite(suite);
                    return ResponseEntity.ok((Object) EvaluationSuiteDto.from(suite));
                })
                .subscribeOn(virtualThreadScheduler)
                .onErrorResume(IllegalArgumentException.class, e -> Mono.just(problem(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage())));
    }

    @GetMapping("/admin/prompts/{name}/evaluation")
    public Mono<ResponseEntity<Object>> findSuite(@PathVariable("name") String name) {
        return Mono.fromCallable(() -> store.findSuite(name)
                        .map(suite -> ResponseEntity.ok((Object) EvaluationSuiteDto.from(suite)))
                        .orElseGet(() -> problem(HttpStatus.NOT_FOUND, "evaluation_cases_missing", "prompt " + name + " has no evaluation suite")))
                .subscribeOn(virtualThreadScheduler);
    }

    @PostMapping("/admin/prompts/{name}/versions/{version}/evaluate")
    public Mono<ResponseEntity<Object>> evaluate(
            @PathVariable("name") String name, @PathVariable("version") int version, @RequestBody EvaluateRequestDto request) {
        return Mono.fromCallable(() -> {
                    var runRequest = new EvalRunRequest(name, version, request.model(), request.minScore() == null ? 1.0 : request.minScore(),
                            request.judgeModel() == null || request.judgeModel().isBlank() ? defaultJudgeModel : request.judgeModel());
                    if (prompts.findByNameAndVersion(name, version).isEmpty()) {
                        return problem(HttpStatus.NOT_FOUND, "prompt_not_found", "prompt " + name + "@" + version + " does not exist");
                    }
                    var cases = store.findSuite(name).map(s -> s.cases()).orElse(java.util.List.of());
                    if (cases.isEmpty()) {
                        return problem(HttpStatus.CONFLICT, "evaluation_cases_missing", "prompt " + name + " has no evaluation cases");
                    }
                    if (runRequest.judgeModel() == null && cases.stream().anyMatch(c -> c.expectation() instanceof Expectation.Judge)) {
                        return problem(HttpStatus.BAD_REQUEST, "invalid_request",
                                "prompt " + name + " has judge cases but no judge model: set aether.evaluation.judge-model or pass judge_model");
                    }
                    var run = Evaluator.run(runRequest, cases, target, judge, UUID.randomUUID().toString(), clock.instant());
                    store.saveRun(run);
                    return ResponseEntity.status(HttpStatus.CREATED).body((Object) EvalRunDto.from(run));
                })
                .subscribeOn(virtualThreadScheduler)
                .onErrorResume(IllegalArgumentException.class, e -> Mono.just(problem(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage())));
    }

    @GetMapping("/admin/prompts/{name}/versions/{version}/evaluations")
    public Mono<ResponseEntity<Object>> runs(@PathVariable("name") String name, @PathVariable("version") int version) {
        return Mono.fromCallable(() -> ResponseEntity.ok((Object) store.runs(name, version).stream().map(EvalRunDto::from).toList()))
                .subscribeOn(virtualThreadScheduler);
    }

    @GetMapping("/admin/evaluations/{id}")
    public Mono<ResponseEntity<Object>> run(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> store.findRun(id)
                        .map(run -> ResponseEntity.ok((Object) EvalRunDto.from(run)))
                        .orElseGet(() -> problem(HttpStatus.NOT_FOUND, "evaluation_not_found", "no evaluation run " + id)))
                .subscribeOn(virtualThreadScheduler);
    }

    static ResponseEntity<Object> problem(HttpStatus status, String code, String detail) {
        return ResponseEntity.status(status).body((Object) new ProblemDto("https://aether.dev/problems/" + code, code, status.value(), detail));
    }
}
