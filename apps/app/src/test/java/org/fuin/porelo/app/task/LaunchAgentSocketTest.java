package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A task the daemon starts gets the agent the daemon found, not the one of its own start. */
class LaunchAgentSocketTest {

    @TempDir Path directory;

    @Test
    void theAgentIsTheOneTheMachinesContextNames() {
        final PoreloContext context =
                new PoreloContext(
                        command -> new CommandResult(command, 0, "", ""),
                        new PoreloPaths(
                                XdgPaths.of(name -> null, directory), directory.resolve("bin")),
                        arguments -> 0,
                        name -> null);
        assertThat(TaskLaunch.agentSocket(context)).isNull();
        assertThat(
                        TaskLaunch.agentSocket(
                                context.withEnvironment(
                                        name ->
                                                name.equals("SSH_AUTH_SOCK")
                                                        ? "/found/later"
                                                        : null)))
                .isEqualTo(Path.of("/found/later"));
    }
}
