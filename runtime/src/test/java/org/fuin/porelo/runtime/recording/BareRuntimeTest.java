package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.junit.jupiter.api.Test;

/**
 * Pins that a runtime without the image, process and host roles is written against the interface
 * without a method that only throws, and that a task is made, run and stopped over it.
 */
class BareRuntimeTest {

    private static final String TASK = "porelo-p-t1";

    @Test
    void everyRoleAnswersAndTheImageProcessAndHostRolesAreAbsent() throws Exception {
        final BareRuntime runtime = new BareRuntime();

        for (final Method role : ContainerRuntime.class.getMethods()) {
            try {
                assertThat(role.invoke(runtime)).as(role.getName()).isNotNull();
            } catch (InvocationTargetException ex) {
                throw new AssertionError(role.getName() + " threw", ex.getCause());
            }
        }
        assertThat(runtime.images()).as("no image role").isEmpty();
        assertThat(runtime.processes()).as("no process role").isEmpty();
        assertThat(runtime.host()).as("no host role").isEmpty();
    }

    @Test
    void aTaskIsMadeStartedRunsACommandAndStops() {
        final BareRuntime runtime = new BareRuntime();

        runtime.containers().create(new ContainerDescription(TASK, "porelo/p"));
        runtime.containers().start(TASK);
        final int exit =
                runtime.commands().ask(TASK, Map.of(), List.of("echo", "marker")).exitCode();
        final boolean stopped = runtime.containers().stop(TASK);

        assertThat(exit).isZero();
        assertThat(stopped).isTrue();
        assertThat(runtime.containers().runs(TASK))
                .isEqualTo(org.fuin.porelo.runtime.container.RunAnswer.ENDED);
        assertThat(runtime.state().tasks.get(TASK).runs)
                .extracting(RecordingRuntime.Run::command)
                .containsExactly(List.of("echo", "marker"));
        assertThat(runtime.state().asked)
                .as("nothing was built or asked of a host")
                .noneMatch(line -> line.startsWith("build ") || line.startsWith("hostAddress "));
    }
}
