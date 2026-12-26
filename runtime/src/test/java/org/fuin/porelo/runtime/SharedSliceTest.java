package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/** The slice a task shares with the containers its builds start. */
class SharedSliceTest {

    private static final String ID = "a".repeat(64);

    private static final String SLICE = "porelo-" + "c".repeat(64) + ".slice";

    private static final String RECORDED =
            "crun\n" + ID + "\n4294967296\n1500000000\n100\nfalse\n" + SLICE + "\n";

    private static Podman podman(final FakeCommandRunner runner) {
        return new Podman(runner, "podman");
    }

    @Test
    void theTasksOwnLimitsAreSetOnItBeforeTheContainerStarts() {
        // Harm: each container of a build takes the whole limit again, beside the task.
        final FakeCommandRunner runner = new FakeCommandRunner().answering("inspect", RECORDED);

        podman(runner).start(ID);

        assertThat(runner.only("set-property").arguments())
                .contains(
                        SLICE,
                        "MemoryMax=4294967296",
                        "MemorySwapMax=4294967296",
                        "TasksMax=300",
                        "CPUQuota=150%");
        final List<String> lines = runner.lines();
        assertThat(lines.indexOf(first(lines, "set-property")))
                .as("the bounds stand before the container's first program")
                .isLessThan(lines.indexOf(first(lines, " start ")));
    }

    private static String first(final List<String> lines, final String part) {
        return lines.stream().filter(line -> line.contains(part)).findFirst().orElseThrow();
    }

    @Test
    void aContainerWhoseLimitsCannotBeSetIsNotStarted() {
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering("inspect", RECORDED)
                        .failing("set-property", 1, "refused");

        assertThatThrownBy(() -> podman(runner).start(ID))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("not started");
    }

    @Test
    void aContainerPodmanPlacedItselfIsLeftAlone() {
        // Harm: a task without containers is held to a slice nobody made, or another unit's.
        for (final String parent : List.of("", "user.slice", "porelo-x.slice")) {
            final FakeCommandRunner runner =
                    new FakeCommandRunner().answering("inspect", RECORDED.replace(SLICE, parent));

            podman(runner).start(ID);

            assertThat(runner.lines()).noneMatch(line -> line.contains("systemctl"));
        }
    }

    @Test
    void aRemovedTaskTakesItsSliceAlong() {
        final FakeCommandRunner runner = new FakeCommandRunner().answering("inspect", RECORDED);

        podman(runner).forceRemove(ID);

        assertThat(runner.lines()).anyMatch(line -> line.contains("stop " + SLICE));
    }

    @Test
    void noProcessorLimitIsSaidAsNone() {
        assertThat(SharedSlice.quota(0)).isEmpty();
        assertThat(SharedSlice.quota(2_000_000_000L)).isEqualTo("200%");
    }
}
