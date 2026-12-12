package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.SystemProgram;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Starts the real pasta, which must know every option the transport's argv carries, such as {@code
 * --map-host-loopback}; CI's runner has an older one. It runs only in the profile {@code probes},
 * on a test machine with a current pasta.
 */
@Tag("probe")
class TransportFenceHardeningTest {

    private static TransportFence fence() {
        return new TransportFence(
                new ProcessCommandRunner(Duration.ofSeconds(15)), List.of(), true);
    }

    @Test
    void theTransportInsideTheNamespaceHasNoNewPrivileges() {
        final Command input = Command.of("cat", "/proc/self/status");
        final TransportFence fence = fence();
        // pasta itself starts without the flag: under no_new_privs AppArmor cannot move it into
        // the profile that lets it make its user namespace, where unprivileged ones are
        // restricted. The transport inside starts through setpriv with it.
        assertThat(fence.command(input).arguments())
                .startsWith(SystemProgram.find("pasta").toString())
                .contains("--no-new-privs");

        final CommandResult result = fence.run(input);

        assertThat(result.exitCode()).as(result.standardError()).isZero();
        assertThat(result.standardOutput()).containsPattern("(?m)^NoNewPrivs:\\s+1$");
    }

    @Test
    void theTransportCannotGainPrivilegesThroughSudo() {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final Command input =
                Command.of("/usr/bin/sudo", "-n", "true")
                        .withEnvironment(java.util.Map.of("LC_ALL", "C"));
        final TransportFence fence = fence();
        assertThat(fence.command(input).arguments()).contains("--no-new-privs");
        final CommandResult result = fence.run(input);

        assertThat(result.standardError())
                .as("exit %s", result.exitCode())
                .contains("sudo:", "no new privileges");
        assertThat(result.exitCode()).isNotZero();
    }
}
