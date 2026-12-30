package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Tests {@link LoginTerminal}: ending a login somebody still works in loses their sign-in. */
class LoginTerminalTest {

    private static final long SECOND = Duration.ofSeconds(1).toNanos();

    private final LoginTerminal terminal = new LoginTerminal(Duration.ofSeconds(2));

    @Test
    void aTerminalAttachedAnewInTimeIsNotClosed() {
        assertThat(terminal.closed(true, 0)).isFalse();
        assertThat(terminal.closed(false, SECOND)).isFalse();
        assertThat(terminal.closed(false, 2 * SECOND)).as("gone for one second").isFalse();
        assertThat(terminal.closed(true, 3 * SECOND - 1)).as("attached anew").isFalse();
        assertThat(terminal.closed(false, 10 * SECOND)).as("counted from here again").isFalse();
        assertThat(terminal.closed(false, 11 * SECOND)).isFalse();
        assertThat(terminal.closed(false, 12 * SECOND)).as("gone for two seconds").isTrue();
    }

    @Test
    void aLoginNobodyAttachedToYetIsNotLeft() {
        assertThat(terminal.closed(false, 0)).isFalse();
        assertThat(terminal.closed(false, 100 * SECOND)).isFalse();
    }

    @Test
    void anAttachedTerminalIsFoundUntilItsProcessEnds() throws Exception {
        final String container = "porelo-login-" + ProcessHandle.current().pid();
        assertThat(LoginTerminal.attached(container)).as("nothing is attached yet").isFalse();
        // Waits on its input under the command line the window's terminal runs.
        final Process attach =
                new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                "echo up; read line",
                                "podman",
                                "attach",
                                "--sig-proxy=false",
                                container)
                        .start();
        try {
            assertThat(attach.inputReader().readLine()).isEqualTo("up");
            assertThat(LoginTerminal.attached(container)).as("while it runs").isTrue();
        } finally {
            attach.destroyForcibly();
        }
        assertThat(attach.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(LoginTerminal.attached(container)).as("once it is killed").isFalse();
    }
}
