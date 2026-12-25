package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm where it is wrong: a start goes on though not every port of its task is held. */
class ShieldHoldCommandTest {

    @TempDir Path dir;

    @Test
    void onePortAnotherProgramHasEndsItNamingThePortAndRecordsNothing() throws Exception {
        final StringWriter err = new StringWriter();
        final Path pid = dir.resolve("ports.pid");
        try (ServerSocket other = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"));
                ServerSocket free = new ServerSocket(0)) {
            final int port = free.getLocalPort();
            free.close();
            final var cli = new picocli.CommandLine(new ShieldHoldCommand());
            cli.setErr(new PrintWriter(err));

            final int exit =
                    cli.execute(
                            "--pid-file",
                            pid.toString(),
                            "--tcp",
                            port + "," + other.getLocalPort(),
                            "--udp",
                            String.valueOf(port));

            assertThat(exit).isEqualTo(73);
            assertThat(err.toString()).contains("tcp " + other.getLocalPort());
            assertThat(pid).doesNotExist();
        }
    }
}
