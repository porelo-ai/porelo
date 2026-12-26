package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.runtime.container.ExecWay;

/** Runs the whole contract of the files once more where the container's exec knows only root. */
class RootOnlyExecFilesTest extends PodmanFilesTest {

    @Override
    protected ExecWay way() {
        return ExecWay.ROOT_ONLY;
    }

    @Override
    protected void found(final List<String> arguments) {
        if (arguments.getFirst().equals("exec")) {
            assertThat(arguments)
                    .as("an exec of the agent's as podman was given it")
                    .startsWith("exec", "--user", "root")
                    .containsSequence(AsUser.of("agent", List.of()));
        }
    }
}
