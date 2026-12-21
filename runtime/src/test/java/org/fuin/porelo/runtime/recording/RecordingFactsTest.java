package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.junit.jupiter.api.Test;

/** Pins what the runtime in memory says it is, and that a test can set what it says. */
class RecordingFactsTest {

    @Test
    void namesItselfAndIsSupportedUntilATestSaysOtherwise() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RuntimeFacts facts = runtime.facts();

        assertThat(facts.kind()).isEqualTo("recording");
        assertThat(facts.version()).isNotBlank();
        assertThat(facts.guarantees())
                .as("it keeps every promise for a task")
                .containsExactlyInAnyOrder(Guarantee.values());
        assertThat(facts.unsupported()).isEmpty();
        assertThat(runtime.state().asked)
                .containsExactly("kind", "version", "guarantees", "unsupported");
    }

    @Test
    void saysTheVersionAndTheReasonATestGaveIt() {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().version = "4.3.1";
        runtime.state().unsupported = "podman 4.3.1 is older than 5.0";

        assertThat(runtime.facts().version()).isEqualTo("4.3.1");
        assertThat(runtime.facts().unsupported()).contains("podman 4.3.1 is older than 5.0");
    }

    @Test
    void keepsNoPromiseATestTookAway() {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().guarantees.remove(Guarantee.KEEPS_WORK_OVER_STOP);

        assertThat(runtime.facts().guarantees()).doesNotContain(Guarantee.KEEPS_WORK_OVER_STOP);
    }

    @Test
    void startsAStoppedTaskAgainUntilATestSaysOtherwise() {
        final RecordingRuntime runtime = new RecordingRuntime();

        assertThat(runtime.restarts()).isPresent();
        runtime.state().restarts = false;
        assertThat(runtime.restarts()).isEmpty();
    }
}
