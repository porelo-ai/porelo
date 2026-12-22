package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link TaskPortRelayCommand}, the half of a forwarded port in the task: it carries a
 * connection from its owner-only socket file to the task's port, records itself, and ends with its
 * standard input, taking its socket and record with it.
 */
class TaskPortRelayCommandTest {

    @TempDir Path dir;

    /** A server standing in for the one in the task, answering each connection with one line. */
    private static ServerSocketChannel server() throws IOException {
        final ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0));
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (server) {
                                while (true) {
                                    try (SocketChannel client = server.accept()) {
                                        client.write(
                                                ByteBuffer.wrap(
                                                        "marker\n"
                                                                .getBytes(
                                                                        StandardCharsets
                                                                                .US_ASCII)));
                                    }
                                }
                            } catch (IOException ex) {
                                // Closed with the test.
                            }
                        });
        return server;
    }

    @Test
    void carriesTheSocketToTheTasksPortAndEndsWithItsInput() throws Exception {
        final Path directory =
                Files.createDirectory(
                        dir.resolve("port-8080"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        final Path socket = directory.resolve("relay.sock");
        final Path record = dir.resolve("port-8080-relay.pid");
        try (ServerSocketChannel task = server();
                PipedOutputStream holder = new PipedOutputStream()) {
            final int port = ((InetSocketAddress) task.getLocalAddress()).getPort();
            final TaskPortRelayCommand command = new TaskPortRelayCommand();
            command.until = new PipedInputStream(holder);
            final StringWriter out = new StringWriter();
            final CommandLine line =
                    new CommandLine(command)
                            .setOut(new PrintWriter(out))
                            .setErr(new PrintWriter(new StringWriter()));
            final CompletableFuture<Integer> ran =
                    CompletableFuture.supplyAsync(
                            () ->
                                    line.execute(
                                            "--socket",
                                            socket.toString(),
                                            "--port",
                                            String.valueOf(port),
                                            "--pid-file",
                                            record.toString()));
            final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (org.fuin.porelo.wire.HelperPid.verified(record).isEmpty()
                    && System.nanoTime() < until) {
                Thread.sleep(20);
            }
            assertThat(org.fuin.porelo.wire.HelperPid.verified(record))
                    .as("recorded, so a stop of the task finds it")
                    .contains(ProcessHandle.current());

            try (SocketChannel client = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
                final ByteBuffer answer = ByteBuffer.allocate(7);
                while (answer.hasRemaining() && client.read(answer) >= 0) {
                    // Read the whole line.
                }
                assertThat(new String(answer.array(), StandardCharsets.US_ASCII))
                        .isEqualTo("marker\n");
            }

            holder.close();
            assertThat(ran.get(10, TimeUnit.SECONDS)).isZero();
        }
        assertThat(socket).as("its socket goes with it").doesNotExist();
        assertThat(record).as("and its record").doesNotExist();
    }

    @Test
    void refusesASocketDirectoryOthersCanEnter() throws Exception {
        final Path directory =
                Files.createDirectory(
                        dir.resolve("open"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwxrwxrwx")));
        final Path socket = directory.resolve("relay.sock");
        final TaskPortRelayCommand command = new TaskPortRelayCommand();
        command.until = new java.io.ByteArrayInputStream(new byte[0]);
        final StringWriter err = new StringWriter();
        final int code =
                new CommandLine(command)
                        .setOut(new PrintWriter(new StringWriter()))
                        .setErr(new PrintWriter(err))
                        .execute("--socket", socket.toString(), "--port", "8080");

        assertThat(code).isEqualTo(73);
        assertThat(err.toString())
                .contains("porelo: The socket's directory " + directory)
                .contains("is not this user's alone");
        assertThat(socket).doesNotExist();
    }

    @Test
    void aHalfNotReleasedByItsStarterBindsAndRecordsNothing() throws Exception {
        final Path directory =
                Files.createDirectory(
                        dir.resolve("closed"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        final Path socket = directory.resolve("relay.sock");
        final Path record = dir.resolve("relay.pid");
        final TaskPortRelayCommand command = new TaskPortRelayCommand();
        // Its starter ended without confirming the run: the input ends at the gate.
        command.until = new java.io.ByteArrayInputStream(new byte[0]);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final int code =
                new CommandLine(command)
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--socket",
                                socket.toString(),
                                "--port",
                                "8080",
                                "--pid-file",
                                record.toString(),
                                "--pid",
                                "42",
                                "--pid-started",
                                java.time.Instant.EPOCH.toString());

        assertThat(code).isEqualTo(org.fuin.porelo.shield.JoinGate.REFUSED);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: "
                                + org.fuin.porelo.shield.JoinGate.NOT_RELEASED
                                + System.lineSeparator());
        assertThat(out.toString().strip()).isEqualTo(org.fuin.porelo.shield.JoinGate.JOINED);
        assertThat(socket).as("nothing bound").doesNotExist();
        assertThat(record).as("nothing recorded").doesNotExist();
    }
}
