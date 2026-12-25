package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm where it is wrong: a name nobody allowed resolves, a client is given an address or a key
 * that leads past the proxy, or a task writes a line of its own into the log others read.
 */
class NameResolverTest {

    private static final int A = 1;

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0);

    /** What one lookup, and each question of standard DNS, has in all. */
    private static final Duration LIMIT = Duration.ofMillis(500);

    private final List<String> log = new CopyOnWriteArrayList<>();

    private volatile boolean admitted = true;

    private volatile NameResolver.Askers askers = (peers, here) -> peers;

    private NameResolver resolver;

    private InetSocketAddress lookups;

    private InetSocketAddress tcp;

    @BeforeEach
    void serve() throws Exception {
        serve(LIMIT);
    }

    private void serve(final Duration limit) throws Exception {
        final ServerSocketChannel asking = ServerSocketChannel.open().bind(ANY_PORT, 4096);
        final ServerSocketChannel listener = ServerSocketChannel.open().bind(ANY_PORT);
        lookups = (InetSocketAddress) asking.getLocalAddress();
        tcp = (InetSocketAddress) listener.getLocalAddress();
        final TaskNames names =
                new TaskNames() {
                    @Override
                    public boolean reaches(final String name) {
                        return name.equals("a.example.org");
                    }

                    @Override
                    public boolean hostService(final String name) {
                        return name.equals("db.example.org");
                    }
                };
        resolver =
                new NameResolver(
                        asking,
                        listener,
                        names,
                        (Inet4Address) InetAddress.ofLiteral("127.0.0.2"),
                        (Inet4Address) InetAddress.ofLiteral("192.0.2.9"),
                        client -> admitted,
                        (peers, here) -> askers.admitted(peers, here),
                        new TaskLog(
                                log::add,
                                Clock.fixed(
                                        Instant.parse("2026-11-14T09:00:00.123Z"), ZoneOffset.UTC)),
                        limit);
        Thread.ofPlatform().daemon(true).start(resolver);
    }

    @AfterEach
    void close() {
        resolver.close();
    }

    @Test
    void anAllowedNameHasTheProxysAddressAndAHostServiceThisHosts() throws Exception {
        assertThat(asked("A.example.org", A)).isEqualTo("0 [127, 0, 0, 2]");
        assertThat(asked("db.example.org", A)).isEqualTo("0 [-64, 0, 2, 9]");
    }

    @ParameterizedTest
    @ValueSource(ints = {28, 65, 64, 16, 255, 4711})
    void anyOtherTypeOfANameThatExistsIsAnsweredEmpty(final int type) throws Exception {
        assertThat(asked("a.example.org", type)).isEqualTo("0 none");
        assertThat(asked("db.example.org", type)).isEqualTo("0 none");
    }

    @ParameterizedTest
    @ValueSource(ints = {A, 28, 65})
    void aNameNobodyAllowedDoesNotExist(final int type) throws Exception {
        assertThat(asked("b.example.org", type)).isEqualTo("3 none");
    }

    @Test
    void theLogHoldsEachQuestionInItsExactForm() throws Exception {
        asked("a.example.org", A);
        asked("B.Example.org", 28);
        asked("db.example.org", 65);
        asked("a.example.org\n2026-11-14T09:00:00Z A x allowed", 4711);

        assertThat(log)
                .containsExactly(
                        "2026-11-14T09:00:00Z A a.example.org allowed",
                        "2026-11-14T09:00:00Z AAAA B.Example.org refused",
                        "2026-11-14T09:00:00Z HTTPS db.example.org allowed",
                        "2026-11-14T09:00:00Z TYPE4711"
                                + " a.example.org?2026-11-14T09?00?00Z?A?x?allowed refused");
    }

    @Test
    void aDotWithinALabelDoesNotMakeAnotherName() throws Exception {
        final byte[] question = question("a.example.org", A);
        // The first label takes the second in: "a", 7 and "example" become one label of nine.
        question[12] = 9;
        question[14] = '.';

        assertThat(read(lookup(question))).isEqualTo("3 none");
        assertThat(log).containsExactly("2026-11-14T09:00:00Z A a?example.org refused");
    }

    @Test
    void whatIsNoQuestionGetsNoAnswerOfAName() throws Exception {
        final byte[] pointer = question("a.example.org", A);
        pointer[12] = (byte) 0xc0;
        assertThat(read(lookup(pointer))).as("a pointer").isEqualTo("1 none");
        final byte[] cut = Arrays.copyOf(question("a.example.org", A), 20);
        assertThat(read(lookup(cut))).as("a name cut off").isEqualTo("1 none");
        final byte[] update = question("a.example.org", A);
        update[2] = 0x28;
        assertThat(read(lookup(update))).as("another kind of message").isEqualTo("4 none");
        final byte[] answer = question("a.example.org", A);
        answer[2] = (byte) 0x80;
        assertThat(resolver.answer(ByteBuffer.wrap(answer))).as("an answer").isNull();
        assertThat(resolver.answer(ByteBuffer.wrap(new byte[11]))).isNull();
        assertThat(log).isEmpty();
    }

    /** The check as the command makes it, over this machine's socket tables. */
    private static NameResolver.Askers ofThisAccount() {
        return SameAccount.ofThisProcess(new ProcNetTcp(), uid -> {})::admitted;
    }

    /** As {@link #ofThisAccount()}, with the connections from some ports made another account's. */
    private static NameResolver.Askers ofThisAccountBut(final Set<Integer> others) {
        final PeerOwners tables = new ProcNetTcp();
        return SameAccount.ofThisProcess(
                        new PeerOwners() {
                            @Override
                            public List<Owner> owners(
                                    final InetSocketAddress peer, final InetSocketAddress local) {
                                throw new UnsupportedOperationException("one at a time");
                            }

                            @Override
                            public Map<InetSocketAddress, List<Owner>> owners(
                                    final Set<InetSocketAddress> peers,
                                    final InetSocketAddress local)
                                    throws IOException {
                                final Map<InetSocketAddress, List<Owner>> found =
                                        new HashMap<>(tables.owners(peers, local));
                                found.replaceAll(
                                        (peer, owners) ->
                                                others.contains(peer.getPort())
                                                        ? List.of(new Owner(4711, true))
                                                        : owners);
                                return found;
                            }
                        },
                        uid -> {})
                ::admitted;
    }

    @Test
    void aBurstOfLookupsIsAnsweredWholeWhileOthersOfItAreAnotherAccounts() throws Exception {
        // Harm: a build that asks many names at once is told that some do not exist, or waits.
        final Set<Integer> others = ConcurrentHashMap.newKeySet();
        askers = ofThisAccountBut(others);
        final byte[] question = question("a.example.org", A);
        final List<Socket> asking = new ArrayList<>();
        final List<Socket> foreign = new ArrayList<>();
        try {
            for (int i = 0; i < 300; i++) {
                if (i % 3 == 0) {
                    final Socket other = new Socket();
                    foreign.add(other);
                    other.bind(ANY_PORT);
                    others.add(other.getLocalPort());
                    other.connect(lookups);
                    try {
                        other.getOutputStream().write(question);
                        other.shutdownOutput();
                    } catch (final SocketException ex) {
                        // Closed already.
                    }
                }
                final Socket client = connected(lookups);
                asking.add(client);
                client.getOutputStream().write(question);
                client.shutdownOutput();
            }
            for (final Socket each : asking) {
                assertThat(read(each.getInputStream().readAllBytes()))
                        .isEqualTo("0 [127, 0, 0, 2]");
            }
            for (final Socket each : foreign) {
                each.setSoTimeout(5000);
                try {
                    assertThat(each.getInputStream().read()).as("no answer").isEqualTo(-1);
                } catch (final SocketException ex) {
                    // Closed unread, which the kernel answers with a reset.
                }
            }
        } finally {
            closed(asking);
            closed(foreign);
        }
        assertThat(log).as("a line for each of the task's own").hasSize(300);
    }

    @Test
    void silentConnectionsOfAnotherAccountDoNotDelayALookupBehindThem() throws Exception {
        // Harm: any account of this host keeps a task from every name.
        final Set<Integer> others = ConcurrentHashMap.newKeySet();
        final NameResolver.Askers check = ofThisAccountBut(others);
        final CountDownLatch looking = new CountDownLatch(1);
        final CountDownLatch all = new CountDownLatch(1);
        final List<Integer> together = new CopyOnWriteArrayList<>();
        askers =
                (peers, here) -> {
                    together.add(peers.size());
                    looking.countDown();
                    try {
                        all.await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return check.admitted(peers, here);
                };
        final List<Socket> silent = new ArrayList<>();
        try (Socket client = new Socket()) {
            for (int i = 0; i < 600; i++) {
                final Socket other = new Socket();
                silent.add(other);
                other.bind(ANY_PORT);
                others.add(other.getLocalPort());
                other.connect(lookups);
                if (i == 0) {
                    // The others wait together while who this one is is looked up.
                    looking.await();
                }
            }
            client.connect(lookups);
            client.setSoTimeout(5000);
            client.getOutputStream().write(question("a.example.org", A));
            client.shutdownOutput();
            final long since = System.nanoTime();
            all.countDown();

            assertThat(read(client.getInputStream().readAllBytes())).isEqualTo("0 [127, 0, 0, 2]");
            assertThat(Duration.ofNanos(System.nanoTime() - since))
                    .as("none of them is waited for")
                    .isLessThan(LIMIT.multipliedBy(4));
            assertThat(together).as("looked up in one reading").containsExactly(1, 600);
        } finally {
            closed(silent);
        }
    }

    @Test
    void aQuestionIsAnsweredOnceItsStreamEndsAndTheConnectionWithIt() throws Exception {
        resolver.close();
        serve(Duration.ofMinutes(5));
        final byte[] question = question("a.example.org", A);
        try (Socket client = connected(lookups)) {
            client.setTcpNoDelay(true);
            client.getOutputStream().write(question, 0, 20);
            Thread.sleep(50);
            client.getOutputStream().write(question, 20, question.length - 20);
            client.setSoTimeout(300);
            assertThatThrownBy(() -> client.getInputStream().read())
                    .as("whole, but its stream goes on")
                    .isInstanceOf(SocketTimeoutException.class);
            client.setSoTimeout(5000);
            client.shutdownOutput();

            assertThat(read(client.getInputStream().readAllBytes())).isEqualTo("0 [127, 0, 0, 2]");
        }
        assertThat(log).hasSize(1);
    }

    @Test
    void theLongestQuestionIsAnsweredAndALongerOrAnEmptyOneIsNot() throws Exception {
        final byte[] question = question("a.example.org", A);

        assertThat(read(lookup(Arrays.copyOf(question, 4096)))).isEqualTo("0 [127, 0, 0, 2]");
        log.clear();
        assertThat(lookup(Arrays.copyOf(question, 4097))).isEmpty();
        assertThat(lookup(new byte[0])).isEmpty();
        assertThat(log).isEmpty();
    }

    @Test
    void aConnectionThatGoesOnSendingIsClosedAtItsOneDeadline() throws Exception {
        // Harm: a few connections that dribble hold every place for good.
        try (Socket client = connected(lookups)) {
            client.setTcpNoDelay(true);
            final long since = System.nanoTime();
            final Thread dribbling =
                    Thread.ofPlatform()
                            .daemon(true)
                            .start(
                                    () -> {
                                        try {
                                            for (int i = 0; i < 100; i++) {
                                                client.getOutputStream().write(0);
                                                Thread.sleep(50);
                                            }
                                        } catch (final Exception ex) {
                                            // Closed.
                                        }
                                    });
            try {
                assertThat(client.getInputStream().read()).isEqualTo(-1);
            } catch (final SocketException ex) {
                // Reset, which is closed too.
            }
            assertThat(Duration.ofNanos(System.nanoTime() - since))
                    .isBetween(LIMIT.dividedBy(2), LIMIT.multipliedBy(5));
            dribbling.interrupt();
            dribbling.join();
        }
        assertThat(log).isEmpty();
    }

    @Test
    void oneMoreThanHavePlacesWaitsAndIsAnsweredOnceOneIsFree() throws Exception {
        // Harm: a lookup of a large burst is lost instead of answered a moment later.
        resolver.close();
        serve(Duration.ofMinutes(5));
        final List<Socket> silent = new ArrayList<>();
        try {
            for (int i = 0; i < LookupListener.MAX_OPEN; i++) {
                silent.add(connected(lookups));
            }
            try (Socket client = connected(lookups)) {
                client.getOutputStream().write(question("a.example.org", A));
                client.shutdownOutput();
                client.setSoTimeout(500);
                assertThatThrownBy(() -> client.getInputStream().read())
                        .as("neither answered nor closed")
                        .isInstanceOf(SocketTimeoutException.class);

                silent.getFirst().close();

                client.setSoTimeout(5000);
                assertThat(read(client.getInputStream().readAllBytes()))
                        .isEqualTo("0 [127, 0, 0, 2]");
            }
        } finally {
            closed(silent);
        }
    }

    @Test
    void anotherAccountsConnectionIsClosedUnreadWhileEveryPlaceIsTaken() throws Exception {
        // Harm: another account's connections wait for places and take them from the task's own.
        resolver.close();
        serve(Duration.ofMinutes(5));
        final Set<Integer> others = ConcurrentHashMap.newKeySet();
        final NameResolver.Askers check = ofThisAccountBut(others);
        final CountDownLatch looked = new CountDownLatch(LookupListener.MAX_OPEN);
        askers =
                (peers, here) -> {
                    peers.forEach(peer -> looked.countDown());
                    return check.admitted(peers, here);
                };
        final List<Socket> silent = new ArrayList<>();
        try (Socket other = new Socket()) {
            for (int i = 0; i < LookupListener.MAX_OPEN; i++) {
                silent.add(connected(lookups));
            }
            // The next one is taken only once each of these has its place.
            looked.await();
            other.bind(ANY_PORT);
            others.add(other.getLocalPort());
            other.connect(lookups);
            other.setSoTimeout(5000);

            assertThat(other.getInputStream().read()).as("closed without a place").isEqualTo(-1);
        } finally {
            closed(silent);
        }
    }

    @Test
    void aLookupOfAnotherAccountOrOfNoneToldGetsNoAnswerAndNoLine() throws Exception {
        final long own =
                SameAccount.effectiveUid(
                        java.nio.file.Files.readString(java.nio.file.Path.of("/proc/self/status")));
        for (final List<PeerOwners.Owner> found :
                List.of(
                        List.of(new PeerOwners.Owner(own + 1, true)),
                        List.<PeerOwners.Owner>of(),
                        List.of(
                                new PeerOwners.Owner(own, true),
                                new PeerOwners.Owner(own + 1, true)))) {
            askers = SameAccount.ofThisProcess((peer, local) -> found, uid -> {})::admitted;
            assertThat(lookup(question("a.example.org", A))).as("%s", found).isEmpty();
        }
        assertThat(log).isEmpty();
    }

    @Test
    void aLookupWhoseAskerIsGoneIsDroppedWithoutALine() throws Exception {
        final CountDownLatch gone = new CountDownLatch(1);
        final CountDownLatch checked = new CountDownLatch(1);
        final NameResolver.Askers check = ofThisAccount();
        askers =
                (peers, here) -> {
                    try {
                        gone.await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    final var admitted = check.admitted(peers, here);
                    checked.countDown();
                    return admitted;
                };
        try (Socket client = connected(lookups)) {
            client.getOutputStream().write(question("a.example.org", A));
        }
        gone.countDown();
        checked.await();

        assertThat(asked("b.example.org", A)).as("the next one's").isEqualTo("3 none");
        assertThat(log).containsExactly("2026-11-14T09:00:00Z A b.example.org refused");
    }

    @Test
    void severalQuestionsAreAnsweredOverOneConnection() throws Exception {
        try (Socket client = connected(tcp)) {
            assertThat(read(over(client, question("a.example.org", A))))
                    .isEqualTo("0 [127, 0, 0, 2]");
            assertThat(read(over(client, question("b.example.org", A)))).isEqualTo("3 none");
        }
    }

    @Test
    void aConnectionThatAsksNothingIsClosedInTime() throws Exception {
        try (Socket client = connected(tcp)) {
            client.getOutputStream().write(0);
            assertThat(client.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void aConnectionOfAnotherAccountIsClosed() throws Exception {
        admitted = false;
        try (Socket client = connected(tcp)) {
            assertThat(client.getInputStream().read()).isEqualTo(-1);
        }
        assertThat(log).isEmpty();
    }

    private static Socket connected(final InetSocketAddress to) throws Exception {
        final Socket client = new Socket(to.getAddress(), to.getPort());
        client.setSoTimeout(5000);
        return client;
    }

    private static byte[] over(final Socket client, final byte[] question) throws Exception {
        final DataOutputStream out = new DataOutputStream(client.getOutputStream());
        out.writeShort(question.length);
        out.write(question);
        out.flush();
        final DataInputStream in = new DataInputStream(client.getInputStream());
        return in.readNBytes(in.readUnsignedShort());
    }

    private String asked(final String name, final int type) throws Exception {
        return read(lookup(question(name, type)));
    }

    /** Asks as the task's forwarder does, and returns all that came back. */
    private byte[] lookup(final byte[] question) throws Exception {
        try (Socket client = connected(lookups)) {
            try {
                client.getOutputStream().write(question);
                client.shutdownOutput();
                return client.getInputStream().readAllBytes();
            } catch (final SocketException ex) {
                // Closed before it was read, which the kernel answers with a reset.
                return new byte[0];
            }
        }
    }

    private static void closed(final List<Socket> sockets) throws IOException {
        for (final Socket each : sockets) {
            each.close();
        }
    }

    /** Writes an answer as its code and the address it holds. */
    private static String read(final byte[] answer) {
        final ByteBuffer in = ByteBuffer.wrap(answer);
        assertThat(in.getShort()).as("the question's id").isEqualTo((short) 4242);
        final int flags = in.getShort() & 0xffff;
        assertThat(flags & 0x8000).as("an answer").isNotZero();
        in.getShort();
        final int answers = in.getShort();
        if (answers == 0) {
            return (flags & 15) + " none";
        }
        final byte[] address = Arrays.copyOfRange(answer, answer.length - 4, answer.length);
        assertThat(ByteBuffer.wrap(answer, answer.length - 10, 4).getInt()).as("kept").isZero();
        return (flags & 15) + " " + Arrays.toString(address);
    }

    private static byte[] question(final String name, final int type) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(4242);
        out.writeShort(0x0100);
        out.writeShort(1);
        out.write(new byte[6]);
        for (final String label : name.split("\\.")) {
            out.writeByte(label.length());
            out.write(label.getBytes(StandardCharsets.ISO_8859_1));
        }
        out.writeByte(0);
        out.writeShort(type);
        out.writeShort(1);
        return bytes.toByteArray();
    }
}
