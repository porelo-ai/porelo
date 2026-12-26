package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.runtime.container.BuildContainers;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/** Where a task's container runs, as podman tells it. */
class PodmanBuildContainersTest {

    private static final String TASK = "a".repeat(64);

    private static final String IMAGE = "b".repeat(64);

    private static final String SLICE = "porelo-" + "e".repeat(64) + ".slice";

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("{{.Image}} " + TASK, IMAGE);

    private BuildContainers.Place place(final String runtime, final String slice) {
        runner.answering(
                "{{.OCIRuntime}}",
                runtime + "\n" + TASK + "\n4294967296\n0\n100\ntrue\n" + slice + "\n");
        return new Podman(runner).buildContainers().orElseThrow().place(TASK);
    }

    @Test
    void aTasksImageAndSliceAreRead() {
        assertThat(place("crun", SLICE)).isEqualTo(new BuildContainers.Place(IMAGE, SLICE, false));
    }

    @Test
    void aTaskWithoutASliceHasNone() {
        // Harm: a build's containers run beside the task's limits.
        assertThat(place("crun", "").slice()).isNull();
    }

    @Test
    void aTaskUnderGvisorIsToldWithTheSliceItsStartMade() {
        // Harm: a build's containers share this host's kernel, which the task was kept from.
        final BuildContainers.Place place = place("/usr/lib/porelo-gvisor/current/runsc", "");

        assertThat(place.gvisor()).isTrue();
        assertThat(place.slice()).startsWith("porelo-").endsWith(".slice");
    }

    @Test
    void anAnswerThatIsNoImageIsRefused() {
        runner.answering("{{.Image}} " + TASK, "sha256:short");

        assertThatThrownBy(() -> place("crun", SLICE)).isInstanceOf(ContainerException.class);
    }
}
