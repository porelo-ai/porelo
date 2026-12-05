package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link LaunchState}: a step moved before the one that settles its input must not go on
 * with "none" (no workspace, so a task starts without its gate), and a launch must not lose the
 * effort it was asked for.
 */
class LaunchStateTest {

    private static TaskLaunch.Request request(final String effort) {
        return new TaskLaunch.Request(
                "marker",
                Path.of("porelo.yml"),
                null,
                null,
                null,
                1,
                null,
                false,
                false,
                "deny",
                true,
                org.fuin.porelo.wire.TaskMode.SHELL,
                null,
                null,
                null,
                60,
                null,
                Map.of(),
                Map.of(),
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                false,
                Map.of(),
                effort,
                false,
                false);
    }

    @Test
    void aValueReadBeforeItsStepSettledItFailsAndNamesIt() {
        final LaunchState.Underway underway = new LaunchState.Underway();

        assertThatThrownBy(underway::workspace)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("workspace is read before the step that settles it");
        assertThatThrownBy(underway::gated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("gated");
        assertThatThrownBy(underway::project)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("project");
    }

    @Test
    void aValueSettledAsNoneReadsBackAsNone() {
        final LaunchState.Underway underway = new LaunchState.Underway();

        underway.workspace(null);
        underway.previewRefusal(null);
        underway.issued(null);

        assertThat(underway.workspace()).isNull();
        assertThat(underway.previewRefusal()).isNull();
        assertThat(underway.issued()).isNull();
    }

    @Test
    void aSettledValueReadsBackAsTheLastOneSet() {
        final LaunchState.Underway underway = new LaunchState.Underway();

        underway.gated(true);
        underway.projectFile(Path.of("first.yml"));
        underway.projectFile(Path.of("judged.yml"));

        assertThat(underway.gated()).isTrue();
        assertThat(underway.projectFile()).isEqualTo(Path.of("judged.yml"));
    }

    @Test
    void aNewUnderwayHoldsNothingOfTheLast() {
        final LaunchState state = new LaunchState(request(null));
        state.underway.gated(true);

        state.underway = new LaunchState.Underway();

        assertThatThrownBy(state.underway::gated).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void goingOnIsNoExitCodeALaunchAnswers() {
        assertThat(LaunchState.GO_ON).isNotEqualTo(TaskLaunch.RETRY).isNegative();
        assertThat(LaunchState.GO_ON).isLessThan(TaskLaunch.RETRY);
    }

    @Test
    void aLaunchKeepsItsRequestAndTheEffortItAsked() {
        final TaskLaunch.Request asked = request("high");

        final LaunchState state = new LaunchState(asked);

        assertThat(state.request).isSameAs(asked);
        assertThat(state.runEffort).isEqualTo("high");
    }
}
