package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;

/** Tests {@link GatelessCheck} alone, over a hand-built input. */
class GatelessCheckTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            """),
                    "test");

    private static final Project WITH_HOST_SERVICES =
            ProjectReader.read(
                    new StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            egress:
                              host_services: [forge.example]
                            """),
                    "test");

    private static StepOutcome<GateChecked> check(
            final Project project, final boolean gated, final boolean opened, final TaskMode mode) {
        return new GatelessCheck()
                .run(new GateToCheck(project, gated, opened, mode), new RecordedNotices());
    }

    private static StartResult.Refused refusal(final StepOutcome<GateChecked> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<GateChecked>) outcome).refusal();
    }

    @Test
    void anOpenGateGoesOn() {
        assertThat(check(PROJECT, true, true, TaskMode.AGENT)).isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void aStartWithoutAGateGoesOn() {
        assertThat(check(WITH_HOST_SERVICES, false, false, TaskMode.AGENT))
                .isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void aGateThatDidNotOpenRefusesAnAgentAndSaysNothingWasCreated() {
        final StartResult.Refused refused = refusal(check(PROJECT, true, false, otherThanShell()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.GATE_NOT_OPEN);
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(refused.detail())
                .containsExactly(
                        "nothing was created; the agent would work in an empty workspace with nowhere to"
                                + " hand its work back. Fix what is said above, or '--attach shell' starts a shell without"
                                + " a gate");
    }

    @Test
    void aShellWithoutAGateStartsWhenNoHostServiceNeedsIt() {
        assertThat(check(PROJECT, true, false, TaskMode.SHELL))
                .isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void hostServicesRefuseEvenAShellWithoutAGate() {
        final StartResult.Refused refused =
                refusal(check(WITH_HOST_SERVICES, true, false, TaskMode.SHELL));

        assertThat(refused.reason()).isEqualTo(StartRefusal.GATE_NOT_OPEN);
        assertThat(refused.detail()).hasSize(1);
        assertThat(refused.detail().get(0))
                .startsWith("nothing was created; the project's host services (forge.example)")
                .endsWith(", since it did not open: fix what is said above");
    }

    private static TaskMode otherThanShell() {
        for (final TaskMode mode : TaskMode.values()) {
            if (mode != TaskMode.SHELL) {
                return mode;
            }
        }
        throw new AssertionError("no mode but a shell");
    }
}
