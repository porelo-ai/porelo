package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link HostKeys#sshCommand}: git runs it through a shell, so every path in it is one
 * word.
 */
class FollowCredentialQuotingTest {

    @Test
    void aPathWithASpaceOrAShellCharacterStaysOneWord(@TempDir Path dir) {

        // Joined as it came, a state directory with a space broke every ssh fetch, and a key path
        // with ';' ran as shell.
        final Path state = dir.resolve("my state");
        final XdgPaths xdg =
                XdgPaths.of(name -> "XDG_STATE_HOME".equals(name) ? state.toString() : null, dir);
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);

        final String command = HostKeys.sshCommand(context.paths().xdg(), "/keys/id;touch x");

        assertThat(command)
                .contains("UserKnownHostsFile=\"" + state.resolve("porelo"))
                .contains("-i '/keys/id;touch x'");
    }
}
