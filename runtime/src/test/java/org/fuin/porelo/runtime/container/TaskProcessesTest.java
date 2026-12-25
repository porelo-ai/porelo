package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.wire.ProcessStart;
import org.junit.jupiter.api.Test;

/** Tests which of several runs go on, against this machine's own process table. */
class TaskProcessesTest {

    @Test
    void onlyARunWhoseProcessIsStillTheOneItWasGoesOn() {
        final long pid = ProcessHandle.current().pid();
        final long started = ProcessStart.ticks(pid).orElseThrow();
        final RunMark runs = new RunMark("abc/" + pid + "/" + started);
        final RunMark reused = new RunMark("abc/" + pid + "/" + (started + 1));
        final RunMark gone = new RunMark("abc/" + Integer.MAX_VALUE + "/" + started);
        final RunMark foreign = new RunMark("another-runtimes");

        assertThat(
                        new Podman(new ProcessCommandRunner())
                                .goingOn(List.of(runs, reused, gone, foreign)))
                .isEqualTo(Set.of(runs));
    }
}
