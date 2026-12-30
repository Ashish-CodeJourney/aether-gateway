package com.aether.gateway.testkit.cassette;

import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;

import static org.assertj.core.api.Assertions.assertThat;

/** A failure as it may be shown: what a test prints ends up in reports and logs. */
class FailureWithoutSecretsTest {

    private static final String KEY = "zebra-crossing-0123456789";
    private final Redaction redaction = Redaction.defaults().secrets(KEY);

    private static String printed(Throwable failure) {
        StringWriter printed = new StringWriter();
        failure.printStackTrace(new PrintWriter(printed, true));
        return printed.toString();
    }

    @Test
    void aFailureThatHoldsNoneIsLeftAlone() {
        IllegalStateException failure = new IllegalStateException("bob@example.com is unknown", new IOException());

        assertThat(redaction.withoutSecrets(failure)).isSameAs(failure);
    }

    @Test
    void oneThatDoesIsReplacedByItsNameItsMaskedTextAndItsStackTrace() {
        IllegalStateException failure = new IllegalStateException("call failed", new IOException("key ...rossing-0...", new RuntimeException()));
        failure.addSuppressed(new IllegalArgumentException("Bearer " + KEY));

        Throwable told = redaction.withoutSecrets(failure);

        assertThat(told).hasMessage("call failed").isNotInstanceOf(AssertionError.class);
        assertThat(told.getStackTrace()).isEqualTo(failure.getStackTrace());
        assertThat(told.getCause()).hasMessage("key ...[SECRET_1]...");
        assertThat(told.getSuppressed()).singleElement().satisfies(suppressed -> assertThat(suppressed.getMessage()).contains("[SECRET_1]"));
        assertThat(printed(told)).contains("java.lang.IllegalStateException: call failed", "Caused by: java.io.IOException: key ...[SECRET_1]...",
                "java.lang.IllegalArgumentException: ", "Caused by: java.lang.RuntimeException").doesNotContain("rossin");
    }

    /** As the exception of an HTTP client does with the body it was answered with. */
    private static final class SaysMoreThanItsMessage extends RuntimeException {
        @Override
        public String toString() {
            return "body " + KEY;
        }
    }

    @Test
    void whatOnlyItsNameForItselfTellsCountsToo() {
        assertThat(printed(redaction.withoutSecrets(new SaysMoreThanItsMessage()))).contains("SaysMoreThanItsMessage").doesNotContain("zebra");
    }

    @Test
    void anAssertionErrorStaysOneAndACircleOfCausesEnds() {
        AssertionError failure = new AssertionError("expected " + KEY);
        IOException cause = new IOException("circle", failure);
        failure.initCause(cause);

        assertThat(redaction.withoutSecrets(failure)).isInstanceOf(AssertionError.class).hasMessage("expected [SECRET_1]");
        assertThat(printed(redaction.withoutSecrets(failure))).doesNotContain("zebra");
    }

    /** JUnit tells a test that was given up from one that failed by the type of what it threw. */
    @Test
    void aFailedAssumptionStaysOne() {
        TestAbortedException abort = new TestAbortedException("Assumption failed: no " + KEY);

        assertThat(redaction.withoutSecrets(abort)).isInstanceOf(TestAbortedException.class).hasMessage("Assumption failed: no [SECRET_1]")
                .hasToString("org.opentest4j.TestAbortedException: Assumption failed: no [SECRET_1]");
        assertThat(redaction.withoutSecrets(new IllegalStateException("call failed", abort)).getCause()).isInstanceOf(TestAbortedException.class);
    }
}
