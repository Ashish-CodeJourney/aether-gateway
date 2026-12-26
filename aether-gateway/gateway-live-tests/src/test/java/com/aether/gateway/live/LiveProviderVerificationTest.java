package com.aether.gateway.live;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

/**
 * The live suite as a Gradle task: {@code ./gradlew :gateway-live-tests:liveTest}.
 * One test per provider and check. A provider whose AETHER_LIVE_* credentials
 * are not in the environment is skipped, never failed, so the task passes on
 * a machine with no credentials at all. With {@code AETHER_LIVE_DRY_RUN=1} it
 * starts mock-provider and runs against that instead of any real provider.
 * See docs/guides/live-verification.md for the variables.
 *
 * <p>Failure messages come from {@link LiveResult}, which is already
 * scrubbed, and carry no cause, so no stack trace can drag a provider's
 * raw error (and whatever credential it echoed) into the test report.
 */
@Tag("live")
class LiveProviderVerificationTest {

    private static final String RESULTS_FILE_SETTING = "AETHER_LIVE_RESULTS_FILE";
    private static final Path DEFAULT_RESULTS_FILE = Path.of("build", "live-results", "results.tsv");

    private static MockProviderProcess mock;
    private static LiveSuite suite;

    @BeforeAll
    static void startSuite() throws IOException, InterruptedException {
        LiveEnv env = LiveEnv.of(System.getenv());
        if (env.enabled(LiveSuite.DRY_RUN_SETTING)) {
            mock = MockProviderProcess.start();
            suite = LiveSuite.dryRun(mock.baseUrl(), System.getenv());
        } else {
            suite = LiveSuite.live(System.getenv());
        }
    }

    @AfterAll
    static void reportAndStop() throws IOException {
        try {
            if (suite != null) {
                Path resultsFile = LiveEnv.of(System.getenv()).get(RESULTS_FILE_SETTING).map(Path::of).orElse(DEFAULT_RESULTS_FILE);
                suite.writeReport(resultsFile);
                System.out.println("Live verification: " + suite.requestsSent() + " request(s) sent. Results (" + resultsFile + "):");
                System.out.print(suite.report());
            }
        } finally {
            if (mock != null) {
                mock.close();
            }
        }
    }

    @TestFactory
    Stream<DynamicContainer> providers() {
        return suite.providers().stream().map(provider -> DynamicContainer.dynamicContainer(provider.id(),
                Arrays.stream(LiveCheck.values()).map(check -> DynamicTest.dynamicTest(check.label(), () -> verify(provider, check)))));
    }

    private static void verify(LiveProvider provider, LiveCheck check) {
        LiveResult result = suite.verify(provider, check);
        switch (result.status()) {
            case PASS -> { }
            case SKIPPED -> Assumptions.abort(result.detail());
            case FAIL -> Assertions.fail(provider.id() + " " + check.label() + ": " + result.detail());
        }
    }
}
