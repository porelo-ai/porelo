package org.fuin.porelo.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.Before;
import io.cucumber.java.Scenario;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.opentest4j.TestAbortedException;

/**
 * Ends a run at its first failed scenario, when {@code porelo.acceptance.failFast} is {@code true}.
 *
 * <p><strong>For a leg, whose job is watched while it runs.</strong> A job's log is not served
 * while it runs, so only the job's own end says that something failed; a leg that went on through
 * every scenario after the first fault said so half an hour late. Each scenario that starts after a
 * failed one is skipped, naming the scenario that failed; the ones already running finish.
 *
 * <p><strong>Off by default.</strong> A run by hand wants every fault at once.
 */
public final class FailFast {

    /** The system property that turns it on. */
    static final String PROPERTY = "porelo.acceptance.failFast";

    /** The first scenario of this run that failed, or {@code null} while none has. */
    private static final AtomicReference<@Nullable String> FAILED = new AtomicReference<>();

    /**
     * Skips the scenario when an earlier one of this run failed and fail-fast is on.
     *
     * @param scenario The scenario about to run.
     * @throws TestAbortedException When it is skipped.
     */
    @Before(order = Integer.MIN_VALUE)
    public void skipAfterAFailure(Scenario scenario) {
        skipIfFailed(Boolean.getBoolean(PROPERTY));
    }

    /**
     * Notes the first failed scenario of the run.
     *
     * @param scenario The scenario that just ran.
     */
    @After(order = Integer.MAX_VALUE)
    public void noteAFailure(Scenario scenario) {
        if (scenario.isFailed()) {
            failed(scenario.getName() + " (" + scenario.getUri() + ":" + scenario.getLine() + ")");
        }
    }

    /**
     * Notes a failed scenario; the first one stays.
     *
     * @param scenario How the scenario is named.
     */
    static void failed(String scenario) {
        FAILED.compareAndSet(null, scenario);
    }

    /**
     * Throws when fail-fast is on and a scenario of this run failed.
     *
     * @param on Whether fail-fast is on.
     * @throws TestAbortedException Naming the scenario that failed.
     */
    static void skipIfFailed(boolean on) {
        final String first = FAILED.get();
        if (on && first != null) {
            throw new TestAbortedException(
                    "skipped: " + PROPERTY + " is on and an earlier scenario failed: " + first);
        }
    }

    /** Forgets the failure noted, for a test of this class alone. */
    static void reset() {
        FAILED.set(null);
    }
}
