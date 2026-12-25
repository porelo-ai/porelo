package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.SocketPeer;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A daemon started before the desktop's agent finds it, and never takes another account's. */
class AgentSocketTest {

    @TempDir Path directory;

    private @Nullable String started;

    private String systemd = "";

    private int exit;

    private long uid = SocketPeer.ownUid();

    private final CommandRunner runner =
            command -> {
                assertThat(command.arguments())
                        .containsExactly("systemctl", "--user", "show-environment");
                return new CommandResult(command, exit, systemd, "");
            };

    private @Nullable String asked(final CommandRunner by) {
        return new AgentSocket(
                        by,
                        () -> LimitFactors.DEFAULT,
                        name -> name.equals("SSH_AUTH_SOCK") ? started : "own " + name,
                        () -> uid)
                .apply("SSH_AUTH_SOCK");
    }

    private ServerSocketChannel listening(final Path socket) throws IOException {
        final ServerSocketChannel channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        channel.bind(UnixDomainSocketAddress.of(socket));
        return channel;
    }

    @Test
    void theAgentSystemdNamesIsTakenOnceItIsThere() throws IOException {
        final Path socket = directory.resolve("agent");
        assertThat(asked(runner)).as("before the desktop names one").isNull();
        try (ServerSocketChannel agent = listening(socket)) {
            assertThat(agent.isOpen()).isTrue();
            systemd = "HOME=/home/x\nSSH_AUTH_SOCK=" + socket + "\nPATH=/evil\n";
            assertThat(asked(runner)).isEqualTo(socket.toString());

            started = "/started/with";
            assertThat(asked(runner)).as("the present one before").isEqualTo(socket.toString());
        }
    }

    @Test
    void anotherAccountsSocketAndOneNobodyListensOnAreNotTaken() throws IOException {
        started = "/started/with";
        final Path socket = directory.resolve("agent");
        systemd = "SSH_AUTH_SOCK=" + socket + "\n";
        try (ServerSocketChannel agent = listening(socket)) {
            assertThat(agent.isOpen()).isTrue();
            uid++;
            assertThat(asked(runner)).as("another account's").isEqualTo(started);
            uid--;
            assertThat(asked(runner)).isEqualTo(socket.toString());
        }
        assertThat(asked(runner)).as("its agent has ended").isEqualTo(started);
        Files.delete(socket);
        Files.writeString(socket, "");
        assertThat(asked(runner)).as("a file").isEqualTo(started);
        systemd = "SSH_AUTH_SOCK=$'\\n'\n";
        assertThat(asked(runner)).isEqualTo(started);
    }

    @Test
    void withoutSystemdTheDaemonsOwnEnvironmentAnswers() {
        started = "/started/with";
        exit = 1;
        assertThat(asked(runner)).isEqualTo(started);
        assertThat(
                        asked(
                                command -> {
                                    throw new CommandException(
                                            command, new IOException("systemctl"));
                                }))
                .isEqualTo(started);
        assertThat(
                        new AgentSocket(
                                        command -> {
                                            throw new AssertionError("asked for another variable");
                                        },
                                        () -> LimitFactors.DEFAULT,
                                        name -> "own " + name,
                                        () -> uid)
                                .apply("PATH"))
                .as("no other variable is taken from systemd")
                .isEqualTo("own PATH");
    }

    // Harm: a check called off goes on with the agent of the daemon's start, and may be believed.
    @Test
    void anInterruptWhileSystemdIsAskedNamesNoOtherAgent() {
        started = "/started/with";
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    asked(
                                            command -> {
                                                Thread.currentThread().interrupt();
                                                return new org.fuin.porelo.core.process
                                                                .ProcessCommandRunner()
                                                        .run(
                                                                org.fuin.porelo.core.process.Command
                                                                        .of("sleep", "30"));
                                            }))
                    .isInstanceOf(org.fuin.porelo.core.process.CalledOff.class);
        } finally {
            Thread.interrupted();
        }
    }
}
