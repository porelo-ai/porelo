package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * This kernel's own rule for a held port, on real sockets. A second account cannot be had here; a
 * socket that does not share meets the same refusal.
 *
 * <p>Harm where it is wrong: what serves a task ends, and another account's program answers in its
 * place.
 */
class HeldPortsTest {

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    private InetSocketAddress address;

    private int port;

    @BeforeEach
    void aFreePort() throws IOException {
        try (ServerSocket free = new ServerSocket(0, 1, LOOPBACK)) {
            port = free.getLocalPort();
        }
        address = new InetSocketAddress(LOOPBACK, port);
    }

    @Test
    void aPortWhoseServerEndedIsRefusedToAProgramThatDoesNotShareIt() throws IOException {
        try (HeldPorts held = new HeldPorts()) {
            assertThat(held.take(List.of(port))).isEmpty();
            HeldPorts.listener(address, 8).close();

            assertThatThrownBy(() -> new ServerSocket(port, 1, LOOPBACK).close())
                    .isInstanceOf(BindException.class);
            assertThatThrownBy(() -> new ServerSocket(port).close())
                    .as("every address of this host, the loopback among them")
                    .isInstanceOf(BindException.class);
        }
        try (ServerSocket free = new ServerSocket(port, 1, LOOPBACK)) {
            assertThat(free.isBound()).as("let go with what held it").isTrue();
        }
    }

    @Test
    void nobodyListeningAConnectionIsRefusedAndOneServedAgainIsAnswered() throws IOException {
        try (HeldPorts held = new HeldPorts()) {
            held.take(List.of(port));
            for (int run = 0; run < 2; run++) {
                assertThatThrownBy(() -> new Socket(LOOPBACK, port).close())
                        .isInstanceOf(ConnectException.class);
                // Closed by the server's side first, which leaves its end of it behind for a while.
                try (ServerSocketChannel listener = HeldPorts.listener(address, 8);
                        Socket client = new Socket(LOOPBACK, port)) {
                    try (SocketChannel taken = listener.accept()) {
                        taken.write(ByteBuffer.wrap(new byte[] {7}));
                    }
                    assertThat(client.getInputStream().readAllBytes()).containsExactly(7);
                }
            }
        }
        try (HeldPorts again = new HeldPorts()) {
            assertThat(again.take(List.of(port)))
                    .as("held anew right after connections ended")
                    .isEmpty();
        }
    }

    @Test
    void whatCouldNotBeHeldIsNamedAndTheRestIsKept() throws IOException {
        try (ServerSocket other = new ServerSocket(0, 1, LOOPBACK);
                HeldPorts held = new HeldPorts()) {
            assertThat(held.take(List.of(other.getLocalPort(), port)))
                    .singleElement()
                    .asString()
                    .startsWith("tcp " + other.getLocalPort());
            assertThatThrownBy(() -> new ServerSocket(port, 1, LOOPBACK).close())
                    .isInstanceOf(BindException.class);
        }
    }
}
