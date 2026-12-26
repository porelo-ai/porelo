package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.process.WindowsSsh;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;

/**
 * An ssh agent of the test's own, never the person's: a program on a socket of the test, on Windows
 * the service every program there shares, so only on a machine made for one build.
 */
final class RunnersSshAgent implements AutoCloseable {

    private static final boolean WINDOWS = HostSystem.current() == HostSystem.WINDOWS;

    private final ProcessCommandRunner runner = new ProcessCommandRunner(Duration.ofSeconds(60));

    private final String socket;

    private final @Nullable Process program;

    private RunnersSshAgent(final String socket, final @Nullable Process program) {
        this.socket = socket;
        this.program = program;
    }

    static RunnersSshAgent start(final Path folder) throws Exception {
        if (WINDOWS) {
            Assumptions.assumeTrue(
                    "true".equals(System.getenv("CI")),
                    "the agent of a person's Windows is left alone");
            final RunnersSshAgent agent =
                    new RunnersSshAgent("\\\\.\\pipe\\openssh-ssh-agent", null);
            agent.service("Set-Service ssh-agent -StartupType Manual; Start-Service ssh-agent");
            return agent;
        }
        final Path socket = folder.resolve("agent");
        final Process program =
                new ProcessBuilder("ssh-agent", "-D", "-a", socket.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        for (int tries = 0; !Files.exists(socket); tries++) {
            if (tries == 100 || !program.isAlive()) {
                program.destroyForcibly();
                throw new IOException("the ssh agent did not start");
            }
            Thread.sleep(100);
        }
        return new RunnersSshAgent(socket.toString(), program);
    }

    /** Where the agent answers. */
    String socket() {
        return socket;
    }

    /** Makes a key, hands it to the agent and leaves only its public file. */
    Path holding(final Path folder, final String type) throws IOException {
        final Path file = folder.resolve("held-" + type);
        runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", type, "-N", "", "-f", file.toString()));
        if (WINDOWS) {
            // Its ssh-add takes no key that others may read.
            OwnerOnlyPaths.close(file);
        }
        add(file.toString());
        Files.delete(file);
        return folder.resolve("held-" + type + ".pub");
    }

    private void add(final String what) {
        runner.runOrFail(
                Command.of(List.of(WINDOWS ? WindowsSsh.program("ssh-add") : "ssh-add", what))
                        .withEnvironment(Map.of("SSH_AUTH_SOCK", socket)));
    }

    private void service(final String words) {
        runner.runOrFail(
                Command.of("powershell", "-NoProfile", "-NonInteractive", "-Command", words));
    }

    @Override
    public void close() throws Exception {
        if (program == null) {
            add("-D");
            service("Stop-Service ssh-agent");
        } else {
            program.destroy();
            program.waitFor(10, TimeUnit.SECONDS);
        }
    }
}
