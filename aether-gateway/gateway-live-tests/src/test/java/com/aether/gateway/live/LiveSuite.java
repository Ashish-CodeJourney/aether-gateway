package com.aether.gateway.live;

import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.batch.BatchProviderException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * One run of the live verification suite: which providers it covers, the
 * request ceiling they share, and every result so far. Driven entirely by
 * the environment it is given, so the same code runs against real
 * providers, against mock-provider in a dry run, and under test.
 */
final class LiveSuite {

    static final String PROVIDERS_SETTING = "AETHER_LIVE_PROVIDERS";
    static final String BATCH_SETTING = "AETHER_LIVE_BATCH";
    static final String DRY_RUN_SETTING = "AETHER_LIVE_DRY_RUN";
    static final String DRY_RUN_API_KEY = "dry-run-key-for-mock-provider";

    private static final String NOT_MOCKABLE = "dry run: mock-provider does not speak this provider's wire format";

    private final LiveEnv env;
    private final List<LiveProvider> providers;
    private final boolean dryRun;
    private final SpendGuard guard;
    private final GuardedHttp http;
    private final SecretScrubber scrubber;
    private final Map<String, LiveTarget.Ready> ready = new HashMap<>();
    private final List<LiveResult> results = new ArrayList<>();

    LiveSuite(LiveEnv env, List<LiveProvider> providers) {
        this(env, providers, false);
    }

    private LiveSuite(LiveEnv env, List<LiveProvider> providers, boolean dryRun) {
        this.env = env;
        this.providers = List.copyOf(providers);
        this.dryRun = dryRun;
        this.guard = SpendGuard.fromEnv(env);
        this.http = GuardedHttp.limitedTo(guard);
        this.scrubber = SecretScrubber.of(providers.stream()
                .flatMap(provider -> provider.secretEnv().stream())
                .flatMap(name -> env.get(name).stream())
                .toList());
    }

    static LiveSuite live(Map<String, String> environment) {
        LiveEnv env = LiveEnv.of(environment);
        return new LiveSuite(env, selected(env), false);
    }

    /**
     * The same suite with every provider that speaks the OpenAI wire format
     * pointed at a local mock-provider. Nothing is taken from the real
     * environment except the provider selection and the request ceiling,
     * so a dry run can neither reach a real provider nor send a real key.
     */
    static LiveSuite dryRun(String mockBaseUrl, Map<String, String> environment) {
        LiveEnv env = dryRunEnvironment(mockBaseUrl, environment);
        return new LiveSuite(env, selected(env), true);
    }

    static LiveEnv dryRunEnvironment(String mockBaseUrl, Map<String, String> environment) {
        LiveEnv real = LiveEnv.of(environment);
        var synthetic = new HashMap<String, String>();
        real.get(PROVIDERS_SETTING).ifPresent(value -> synthetic.put(PROVIDERS_SETTING, value));
        real.get(SpendGuard.SETTING).ifPresent(value -> synthetic.put(SpendGuard.SETTING, value));
        synthetic.put(BATCH_SETTING, "1");
        LiveProviders.all().stream().filter(LiveProvider::mockable).forEach(provider -> {
            synthetic.put(provider.envPrefix() + "_API_KEY", DRY_RUN_API_KEY);
            synthetic.put(provider.envPrefix() + "_BASE_URL", mockBaseUrl + "/v1");
        });
        return LiveEnv.of(synthetic);
    }

    private static List<LiveProvider> selected(LiveEnv env) {
        List<String> ids = env.get(PROVIDERS_SETTING).stream()
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(String::strip)
                .filter(id -> !id.isEmpty())
                .toList();
        return ids.isEmpty() || ids.contains("all")
                ? LiveProviders.all()
                : ids.stream().map(LiveProviders::byId).toList();
    }

    List<LiveProvider> providers() {
        return providers;
    }

    LiveResult verify(LiveProvider provider, LiveCheck check) {
        Outcome outcome = outcome(provider, check);
        var result = new LiveResult(provider.id(), check, outcome.status(), scrubber.scrub(outcome.detail()));
        results.add(result);
        return result;
    }

    List<LiveResult> results() {
        return List.copyOf(results);
    }

    /** One {@code provider<TAB>check<TAB>status<TAB>detail} line per result, the format the workflow summary reads. */
    String report() {
        return results.stream().map(LiveResult::tsvLine).collect(Collectors.joining("\n", "", "\n"));
    }

    void writeReport(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, report());
    }

    int requestsSent() {
        return guard.requestsSent();
    }

    private record Outcome(LiveResult.Status status, String detail) {
        static Outcome skipped(String reason) {
            return new Outcome(LiveResult.Status.SKIPPED, reason);
        }

        static Outcome failed(String problem) {
            return new Outcome(LiveResult.Status.FAIL, problem);
        }
    }

    private Outcome outcome(LiveProvider provider, LiveCheck check) {
        if (dryRun && !provider.mockable()) {
            return Outcome.skipped(NOT_MOCKABLE);
        }
        try {
            return switch (target(provider)) {
                case LiveTarget.NotConfigured unconfigured ->
                        Outcome.skipped("not configured: set " + String.join(", ", unconfigured.missingEnv()));
                case LiveTarget.Ready target -> verify(provider, check, target);
            };
        } catch (AssertionError | RuntimeException problem) {
            return Outcome.failed(guard.tripped() ? guard.ceilingMessage() : describe(problem));
        }
    }

    private Outcome verify(LiveProvider provider, LiveCheck check, LiveTarget.Ready target) {
        Optional<String> skipReason = LiveChecks.skipReason(check, provider, target, env.enabled(BATCH_SETTING));
        if (skipReason.isPresent()) {
            return Outcome.skipped(skipReason.get());
        }
        if (guard.exhausted()) {
            return Outcome.failed(guard.ceilingMessage());
        }
        LiveChecks.run(check, target);
        return new Outcome(LiveResult.Status.PASS, "");
    }

    private LiveTarget target(LiveProvider provider) {
        LiveTarget.Ready built = ready.get(provider.id());
        if (built != null) {
            return built;
        }
        LiveTarget resolved = provider.resolve(env, http);
        if (resolved instanceof LiveTarget.Ready target) {
            ready.put(provider.id(), target);
        }
        return resolved;
    }

    private static String describe(Throwable problem) {
        return switch (problem) {
            case AssertionError failed -> String.valueOf(failed.getMessage());
            case ProviderStreamException rejected ->
                    "provider error " + rejected.errorCode() + " (HTTP " + rejected.httpStatus() + "): " + rejected.getMessage();
            case BatchProviderException rejected -> "batch error (HTTP " + rejected.status() + "): " + rejected.getMessage();
            default -> problem.getClass().getSimpleName() + ": " + problem.getMessage();
        };
    }
}
