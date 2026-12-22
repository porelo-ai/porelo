package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import org.fuin.porelo.shield.JoinGate;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * Tests for {@link ShieldReadCommand} as a watcher starts it in a task's network: it waits at its
 * gate, and one its starter does not release ends before it binds the firewall's log or reports
 * anything.
 */
class ShieldReadCommandTest {

    @Test
    void aReaderNotReleasedByItsStarterReadsNothing() {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        // An unused group: had the reader gone past its gate, it would have tried to bind it.
        final int code =
                new CommandLine(new ShieldReadCommand(new ByteArrayInputStream(new byte[0])))
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--group",
                                "4321",
                                "--pid",
                                "42",
                                "--pid-started",
                                Instant.EPOCH.toString());

        assertThat(code).isEqualTo(JoinGate.REFUSED);
        assertThat(err.toString())
                .isEqualTo("porelo: " + JoinGate.NOT_RELEASED + System.lineSeparator());
        assertThat(out.toString().strip()).isEqualTo(JoinGate.JOINED);
    }

    @Test
    void aReaderToldTheProcessWithoutItsStartIsRefused() {
        final StringWriter err = new StringWriter();
        final int code =
                new CommandLine(new ShieldReadCommand(new ByteArrayInputStream(new byte[0])))
                        .setErr(new PrintWriter(err, true))
                        .execute("--pid", "42");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("--pid-started");
    }
}
