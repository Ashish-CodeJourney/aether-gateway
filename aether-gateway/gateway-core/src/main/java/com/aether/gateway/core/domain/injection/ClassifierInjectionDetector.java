package com.aether.gateway.core.domain.injection;

import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.InjectionClassifierPort;
import com.aether.gateway.core.port.PromptInjectionDetectorPort;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Issue #31: runs the rule-based detector first and asks the classifier only about text
 * the rules found clean, within a latency budget. An overrun or error fails open (the
 * text passes) or closed (reported as {@code classifier_unavailable}). Each classifier
 * consultation reports one outcome: injection, clean, fail_open or fail_closed.
 */
public final class ClassifierInjectionDetector implements PromptInjectionDetectorPort {

    private final PromptInjectionDetectorPort rules;
    private final InjectionClassifierPort classifier;
    private final Duration budget;
    private final ClassifierFailMode failMode;
    private final Consumer<String> outcomes;

    public ClassifierInjectionDetector(
            PromptInjectionDetectorPort rules, InjectionClassifierPort classifier, Duration budget,
            ClassifierFailMode failMode, Consumer<String> outcomes) {
        this.rules = rules;
        this.classifier = classifier;
        this.budget = budget;
        this.failMode = failMode;
        this.outcomes = outcomes;
    }

    @Override
    public PromptInjectionDetectorPort chargedTo(ChatCompletionUseCase chat) {
        return new ClassifierInjectionDetector(rules, classifier.chargedTo(chat), budget, failMode, outcomes);
    }

    @Override
    public List<String> detect(String text) {
        List<String> matched = rules.detect(text);
        if (!matched.isEmpty()) {
            return matched;
        }
        try {
            boolean injection = classify(text).get(budget.toMillis(), TimeUnit.MILLISECONDS);
            outcomes.accept(injection ? "injection" : "clean");
            return injection ? List.of("classifier") : List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed();
        } catch (Exception e) {
            return failed();
        }
    }

    private CompletableFuture<Boolean> classify(String text) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                result.complete(classifier.isInjection(text));
            } catch (Exception e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    private List<String> failed() {
        if (failMode == ClassifierFailMode.CLOSED) {
            outcomes.accept("fail_closed");
            return List.of("classifier_unavailable");
        }
        outcomes.accept("fail_open");
        return List.of();
    }
}
