package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.GvisorInstallation;
import org.fuin.porelo.app.base.GvisorInstallation.Found;
import org.fuin.porelo.app.base.GvisorInstallation.State;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.project.TaskRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asks whether a runtime can carry a task here. Harm where it is wrong: a task its project wants
 * behind gVisor's kernel starts without it, or without its bounds.
 */
class RuntimeCheckTest {

    private static final Found INSTALLED =
            new Found(State.INSTALLED, GvisorInstallation.RELEASE, List.of(), null);

    @TempDir Path features;

    private RuntimeCheck check(final Found found, final boolean bounds) {
        return new RuntimeCheck(
                new RuntimeCheck.Parts(() -> found, FeatureLocks.at(features), () -> bounds));
    }

    @Test
    void gvisorCarriesATaskOnlyWhereItIsInstalledAndItsBoundsHold() {
        assertThat(check(INSTALLED, true).refusal(TaskRuntime.GVISOR)).isEmpty();

        assertThat(check(INSTALLED, false).refusal(TaskRuntime.GVISOR))
                .hasValueSatisfying(
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
                            assertThat(refused.detail().getFirst()).contains("user manager");
                        });
    }

    @Test
    void whatIsMissingIsNamedWithTheCommandThatInstallsIt() {
        for (final Found found :
                List.of(
                        new Found(State.ABSENT, null, List.of(), null),
                        new Found(State.PARTIAL, "20200101.0", List.of("runsc"), null),
                        new Found(State.UNREAD, null, List.of(), "runsc is not root's"))) {
            assertThat(check(found, true).refusal(TaskRuntime.GVISOR))
                    .as(found.state().name())
                    .hasValueSatisfying(
                            refused -> {
                                assertThat(refused.reason().exitCode()).isEqualTo(69);
                                assertThat(refused.nothingCreated()).isTrue();
                                assertThat(refused.detail().getFirst())
                                        .contains(
                                                GvisorInstallation.INSTALL,
                                                GvisorInstallation.RELEASE);
                            });
        }
        assertThat(
                        check(new Found(State.PARTIAL, "20200101.0", List.of("runsc"), null), true)
                                .fault())
                .hasValueSatisfying(line -> assertThat(line).contains("20200101.0", "runsc"));
    }

    @Test
    void theStandardRuntimeAsksNothingOfGvisor() {
        final RuntimeCheck asking =
                new RuntimeCheck(
                        new RuntimeCheck.Parts(
                                () -> {
                                    throw new AssertionError("asked");
                                },
                                FeatureLocks.at(features),
                                () -> false));

        assertThat(asking.refusal(TaskRuntime.STANDARD)).isEmpty();
        assertThat(asking.refusalOf(null)).as("made before runtimes had names").isEmpty();
    }

    @Test
    void aTaskMadeForARuntimeNobodyKnowsHereIsNotStarted() {
        assertThat(check(INSTALLED, true).refusalOf("other")).isPresent();
        assertThat(check(INSTALLED, true).refusalOf("gvisor")).isEmpty();
    }

    @Test
    void aStartIsRefusedWhileGvisorIsBeingTakenOut() throws Exception {
        Files.createFile(features.resolve("gvisor.lock"));
        Files.createDirectory(features.resolve("gvisor.d"));
        final var removal = (FeatureLocks.Taken) FeatureLocks.at(features).take("gvisor");
        try (AutoCloseable taken = removal.lock()) {
            assertThat(check(INSTALLED, true).refusal(TaskRuntime.GVISOR))
                    .hasValueSatisfying(
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(StartRefusal.GVISOR_BEING_TAKEN_OUT));
        }
        assertThat(check(INSTALLED, true).refusal(TaskRuntime.GVISOR)).isEmpty();
    }
}
