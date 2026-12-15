package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link AgentChoice#considerAgent}: a refusal says what is wrong with the agent asked
 * for.
 */
class ConsiderAgentTest {

    @Test
    void anAgentThatIsInstalledButDidNotStartIsSaidAsSuchNeverAsNoneFound(@TempDir final Path dir)
            throws IOException {

        // "No agent named 'agent-a' is installed. Found: none" while it was installed: its adapter
        // had not started, and the reason was left out.
        final Path agents = Files.createDirectories(dir.resolve("adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(agents, "agent-a");
        Files.writeString(
                adapter,
                AgentFixture.describing("agent-a") + "echo 'cannot bind its socket' >&2\nexit 3\n");
        Files.setPosixFilePermissions(adapter, PosixFilePermissions.fromString("rwx------"));

        final AgentChoice.Choice choice =
                AgentChoice.considerAgent(
                        new PoreloContext(
                                new org.fuin.porelo.testing.FakeCommandRunner(),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                command -> 0),
                        new InstalledAgents(
                                new AgentDirectory(List.of(agents)), dir.resolve("run")),
                        "agent-a",
                        null);

        assertThat(choice.detail())
                .contains("'agent-a' is installed but did not start")
                .doesNotContain("Found: none");
    }
}
