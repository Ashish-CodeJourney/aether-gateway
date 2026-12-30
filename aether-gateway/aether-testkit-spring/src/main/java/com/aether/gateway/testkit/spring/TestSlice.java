package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.cassette.CassetteSession;

import java.util.Optional;
import java.util.function.Function;

/** The part of an application context that is swapped for each test. There is one in every context an annotation of this package customizes. */
interface TestSlice {

    /**
     * Gives the context's stand-ins to this test, until {@link Running#end}.
     *
     * @param cassette opens the test's cassette given the settings of the application it must never hold; empty when the test has none
     */
    Running begin(Optional<Function<Secrets, CassetteSession>> cassette);

    /** Whether a test without a cassette annotation has a cassette too. */
    boolean alwaysOnCassettes();

    /** One test's time on the context. */
    interface Running {

        Optional<AetherTestGateway> gateway();

        Optional<CassetteSession> cassette();

        /** What went wrong without failing the test, such as an error the application caught. */
        Optional<AssertionError> swallowed();

        /** This failure without the application's secrets, which a provider or an unmatched request may have repeated. */
        Throwable asItMayBeShown(Throwable failure);

        /** Takes the context's stand-ins away from this test. */
        void end();
    }
}
