package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketOption;
import java.net.SocketTimeoutException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Harm where it is wrong: another account's connections keep the task's own from being served, or a
 * moment without descriptors ends a task's program.
 */
@Timeout(60)
class AcceptorTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0);

    private static final int TOGETHER = 4;

    /** The far ports of another account's connections. */
    private final Set<Integer> others = ConcurrentHashMap.newKeySet();

    /** How many connections each reading looked up. */
    private final List<Integer> readings = new CopyOnWriteArrayList<>();

    private final CountDownLatch looking = new CountDownLatch(1);

    /** The first reading goes on once this is open. */
    private final CountDownLatch goOn = new CountDownLatch(1);

    private final BlockingQueue<SocketChannel> served = new LinkedBlockingQueue<>();

    private final List<Socket> clients = new ArrayList<>();

    private ServerSocketChannel listener;

    private Acceptor acceptor;

    @BeforeEach
    void bind() throws Exception {
        listener = ServerSocketChannel.open().bind(ANY_PORT, 64);
    }

    @AfterEach
    void close() throws Exception {
        goOn.countDown();
        acceptor.close();
        for (final Socket each : clients) {
            each.close();
        }
        for (final SocketChannel each : served) {
            each.close();
        }
    }

    @Test
    void connectionsThatWaitTogetherAreLookedUpInOneReadingUpToTheBound() throws Exception {
        accepting(listener, new Semaphore(64));
        client(false);
        assertThat(looking.await(30, TimeUnit.SECONDS)).isTrue();
        for (int i = 0; i < TOGETHER + 2; i++) {
            client(false);
        }
        goOn.countDown();

        for (int i = 0; i < 1 + TOGETHER + 2; i++) {
            assertThat(served.poll(30, TimeUnit.SECONDS)).as("connection %s", i).isNotNull();
        }
        assertThat(readings).containsExactly(1, TOGETHER, 2);
    }

    @Test
    void anotherAccountsAreClosedUnreadThoughNoPlaceIsFree() throws Exception {
        accepting(listener, new Semaphore(1));
        client(false);
        assertThat(looking.await(30, TimeUnit.SECONDS)).isTrue();
        final Socket own = client(false);
        final Socket other = client(true);
        other.getOutputStream().write(1);
        goOn.countDown();

        other.setSoTimeout(5000);
        assertThat(ended(other)).as("the other account's connection is closed").isTrue();
        assertThat(served.poll(30, TimeUnit.SECONDS)).as("the first has the place").isNotNull();
        own.setSoTimeout(300);
        assertThatThrownBy(() -> own.getInputStream().read())
                .as("the second waits and is not closed")
                .isInstanceOf(SocketTimeoutException.class);
        assertThat(served).as("served without a place").isEmpty();
    }

    @Test
    void failedAcceptsAreTriedAgainUntilTenInARow() throws Exception {
        goOn.countDown();
        final Failing failing = new Failing(listener);
        failing.left.set(3);
        final Thread accepting = accepting(failing, new Semaphore(64));
        client(false);
        assertThat(served.poll(30, TimeUnit.SECONDS)).as("served after three").isNotNull();

        failing.failed.set(0);
        failing.left.set(Integer.MAX_VALUE);
        // Ends an accept that is under way already.
        client(false);

        accepting.join(30_000);
        assertThat(accepting.isAlive()).as("it gave up").isFalse();
        // One more where it failed right after a connection was taken, which is not in a row yet.
        assertThat(failing.failed.get())
                .as("failures in a row")
                .isBetween(Acceptor.MAX_FAILURES, Acceptor.MAX_FAILURES + 1);
    }

    @Test
    void closedItEndsAConnectionThatStillWaitsForItsPlace() throws Exception {
        final Thread accepting = accepting(listener, new Semaphore(0));
        goOn.countDown();
        final Socket waiting = client(false);
        assertThat(looking.await(30, TimeUnit.SECONDS)).isTrue();

        acceptor.close();

        waiting.setSoTimeout(5000);
        assertThat(ended(waiting)).isTrue();
        accepting.join(30_000);
        assertThat(accepting.isAlive()).isFalse();
        assertThat(served).isEmpty();
    }

    private Thread accepting(final ServerSocketChannel from, final Semaphore places) {
        acceptor =
                new Acceptor(
                        from,
                        (peers, here) -> {
                            readings.add(peers.size());
                            looking.countDown();
                            try {
                                goOn.await();
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            return peers.stream()
                                    .filter(peer -> !others.contains(peer.getPort()))
                                    .collect(Collectors.toSet());
                        },
                        TOGETHER,
                        places,
                        Duration.ofMillis(100));
        return Thread.ofPlatform()
                .daemon(true)
                .start(
                        () -> {
                            try {
                                acceptor.accept(served::add);
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        });
    }

    private Socket client(final boolean another) throws IOException {
        final Socket client = new Socket();
        clients.add(client);
        client.bind(ANY_PORT);
        if (another) {
            others.add(client.getLocalPort());
        }
        client.connect(listener.getLocalAddress());
        return client;
    }

    /** Whether the other side closed it: its end is read, or the kernel's reset. */
    private static boolean ended(final Socket client) throws IOException {
        try {
            return client.getInputStream().read() == -1;
        } catch (final SocketTimeoutException ex) {
            return false;
        } catch (final SocketException ex) {
            return true;
        }
    }

    /** A listener whose accepts fail as often as it is told, as without a free descriptor. */
    private static final class Failing extends ServerSocketChannel {

        private final ServerSocketChannel real;

        private final AtomicInteger left = new AtomicInteger();

        private final AtomicInteger failed = new AtomicInteger();

        Failing(final ServerSocketChannel real) {
            super(real.provider());
            this.real = real;
        }

        @Override
        public SocketChannel accept() throws IOException {
            if (left.get() > 0) {
                left.decrementAndGet();
                failed.incrementAndGet();
                throw new IOException("Too many open files");
            }
            return real.accept();
        }

        @Override
        public ServerSocketChannel bind(final SocketAddress local, final int backlog) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> ServerSocketChannel setOption(final SocketOption<T> name, final T value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T getOption(final SocketOption<T> name) throws IOException {
            return real.getOption(name);
        }

        @Override
        public Set<SocketOption<?>> supportedOptions() {
            return real.supportedOptions();
        }

        @Override
        public ServerSocket socket() {
            return real.socket();
        }

        @Override
        public SocketAddress getLocalAddress() throws IOException {
            return real.getLocalAddress();
        }

        @Override
        protected void implCloseSelectableChannel() throws IOException {
            real.close();
        }

        @Override
        protected void implConfigureBlocking(final boolean block) throws IOException {
            real.configureBlocking(block);
        }
    }
}
