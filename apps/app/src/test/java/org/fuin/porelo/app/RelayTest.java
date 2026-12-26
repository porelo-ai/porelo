package org.fuin.porelo.app;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link Relay} in a process of its own, through both commands that use it, since only a
 * process has a standard output whose reader can go.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class RelayTest {

    /** The first word of the service, so that a test knows the relay stands. */
    private static final String READY = "ready";

    @TempDir Path dir;

    /** Harm: every client that goes leaves a process and a connection on the host for good. */
    @ParameterizedTest
    @ValueSource(strings = {"daemon", "service"})
    void endsWithinSecondsWhenItsClientIsGoneThoughTheServiceIsSilent(final String command)
            throws Exception {
        try (ServerSocketChannel server = listen()) {
            final Process relay = start(command);
            try (SocketChannel service = server.accept()) {
                ready(service, relay);

                relay.getInputStream().close();
                relay.getOutputStream().close();

                assertThat(relay.waitFor(5, TimeUnit.SECONDS)).as("the relay ended").isTrue();
                assertThat(service.read(ByteBuffer.allocate(1)))
                        .as("the service sees the end")
                        .isEqualTo(-1);
                assertThat(relay.exitValue()).as(said()).isEqualTo(70);
                assertThat(said()).contains("nobody reads standard output any more");
            } finally {
                relay.destroyForcibly();
            }
        }
    }

    /** Harm: a stream goes on being sent to a client that is gone. */
    @ParameterizedTest
    @ValueSource(strings = {"daemon", "service"})
    void endsWithinSecondsWhenItsClientIsGoneThoughTheServiceKeepsSending(final String command)
            throws Exception {
        try (ServerSocketChannel server = listen()) {
            final Process relay = start(command);
            try (SocketChannel service = server.accept()) {
                ready(service, relay);
                final CompletableFuture<Void> refused =
                        CompletableFuture.runAsync(
                                () -> {
                                    try {
                                        while (true) service.write(ByteBuffer.allocate(1024));
                                    } catch (IOException ex) {
                                        // The relay's connection is gone.
                                    }
                                });

                relay.getInputStream().close();
                relay.getOutputStream().close();

                assertThat(relay.waitFor(5, TimeUnit.SECONDS)).as("the relay ended").isTrue();
                refused.get(5, TimeUnit.SECONDS);
                assertThat(relay.exitValue()).as(said()).isEqualTo(70);
            } finally {
                relay.destroyForcibly();
            }
        }
    }

    /** Harm: a short request, whose input ends at once, loses the answer it waits for. */
    @ParameterizedTest
    @ValueSource(strings = {"daemon", "service"})
    void aRequestWhoseInputEndedGetsItsWholeAnswerHoweverLateItComes(final String command)
            throws Exception {
        try (ServerSocketChannel server = listen()) {
            final Process relay = start(command);
            try (SocketChannel service = server.accept()) {
                relay.getOutputStream().close();
                assertThat(service.read(ByteBuffer.allocate(1)))
                        .as("the request's end arrives")
                        .isEqualTo(-1);

                assertThat(relay.waitFor(10, TimeUnit.SECONDS)).as("ended early").isFalse();
                service.write(ByteBuffer.wrap("the whole answer".getBytes(UTF_8)));
                service.close();

                assertThat(new String(relay.getInputStream().readAllBytes(), UTF_8))
                        .isEqualTo("the whole answer");
                assertThat(relay.waitFor(5, TimeUnit.SECONDS)).as("the relay ended").isTrue();
                assertThat(relay.exitValue()).as(said()).isZero();
                assertThat(said()).isEmpty();
            } finally {
                relay.destroyForcibly();
            }
        }
    }

    /** Harm: a connection held ready, or a stream with nothing to tell, breaks off by itself. */
    @ParameterizedTest
    @ValueSource(strings = {"daemon", "service"})
    void staysWhileItsClientReadsThoughNobodySaysAnything(final String command) throws Exception {
        try (ServerSocketChannel server = listen()) {
            final Process relay = start(command);
            try (SocketChannel service = server.accept()) {
                assertThat(relay.waitFor(5, TimeUnit.SECONDS)).as("ended by itself").isFalse();
                ready(service, relay);
                assertThat(relay.waitFor(5, TimeUnit.SECONDS)).as("ended in silence").isFalse();
                ready(service, relay);
            } finally {
                relay.destroyForcibly();
            }
        }
    }

    private ServerSocketChannel listen() throws IOException {
        final ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(dir.resolve("served.sock")));
        return server;
    }

    private static void ready(final SocketChannel service, final Process relay) throws IOException {
        service.write(ByteBuffer.wrap(READY.getBytes(UTF_8)));
        assertThat(new String(relay.getInputStream().readNBytes(READY.length()), UTF_8))
                .isEqualTo(READY);
    }

    private Process start(final String command) throws IOException {
        final ProcessBuilder builder =
                new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        System.getProperty("java.class.path"),
                        RelayChild.class.getName(),
                        command,
                        dir.resolve("served.sock").toString());
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.redirectError(dir.resolve("err").toFile());
        return builder.start();
    }

    private String said() throws IOException {
        return Files.readString(dir.resolve("err"));
    }
}
