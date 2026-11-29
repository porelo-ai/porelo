package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A readiness answer must use the same findings it returns. */
class MachineReadinessTest {
    @Test
    void readinessAndFindingsComeFromOneImmutableReading() {
        final AtomicInteger calls = new AtomicInteger();
        final List<Probe> findings =
                new ArrayList<>(List.of(Probe.missing("git", "absent", "install git")));
        final var result =
                MachineReadiness.assess(
                        () -> {
                            calls.incrementAndGet();
                            return findings;
                        });
        findings.clear();
        assertThat(result.ready()).as("missing dependencies refuse readiness").isFalse();
        assertThat(result.probes())
                .as("the returned findings cannot drift after assessment")
                .hasSize(1);
        assertThat(calls.get()).as("one observation supplies both fields").isEqualTo(1);
    }

    @Test
    void degradedAndUnknownFindingsDoNotPreventWork() {
        final var result =
                MachineReadiness.assess(
                        () ->
                                List.of(
                                        Probe.degraded("one", "degraded", "inspect"),
                                        Probe.unknown("two", "unknown", "inspect")));
        assertThat(result.ready())
                .as("the readiness rule preserves usable degraded machines")
                .isTrue();
    }
}
