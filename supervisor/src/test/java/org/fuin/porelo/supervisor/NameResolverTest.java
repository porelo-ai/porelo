package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

    private final List<String> log = new CopyOnWriteArrayList<>();

    private volatile boolean admitted = true;

    private volatile NameResolver.Senders senders = (from, receiver) -> from;

    private NameResolver resolver;

    private InetSocketAddress udp;

    private InetSocketAddress tcp;

    @BeforeEach
    void serve() throws Exception {
        final DatagramChannel datagrams = DatagramChannel.open().bind(ANY_PORT);
        final ServerSocketChannel listener = ServerSocketChannel.open().bind(ANY_PORT);
        udp = (InetSocketAddress) datagrams.getLocalAddress();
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
                        datagrams,
                        listener,
                        names,
                        (Inet4Address) InetAddress.ofLiteral("127.0.0.2"),
                        (Inet4Address) InetAddress.ofLiteral("192.0.2.9"),
                        client -> admitted,
                        (from, receiver) -> senders.admitted(from, receiver),
                        new TaskLog(
                                log::add,
                                Clock.fixed(
                                        Instant.parse("2026-11-14T09:00:00.123Z"), ZoneOffset.UTC)),
                        Duration.ofMillis(500));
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

        assertThat(read(datagram(question))).isEqualTo("3 none");
        assertThat(log).containsExactly("2026-11-14T09:00:00Z A a?example.org refused");
    }

    @Test
    void whatIsNoQuestionGetsNoAnswerOfAName() throws Exception {
        final byte[] pointer = question("a.example.org", A);
        pointer[12] = (byte) 0xc0;
        assertThat(read(datagram(pointer))).as("a pointer").isEqualTo("1 none");
        final byte[] cut = Arrays.copyOf(question("a.example.org", A), 20);
        assertThat(read(datagram(cut))).as("a name cut off").isEqualTo("1 none");
        final byte[] update = question("a.example.org", A);
        update[2] = 0x28;
        assertThat(read(datagram(update))).as("another kind of message").isEqualTo("4 none");
        final byte[] answer = question("a.example.org", A);
        answer[2] = (byte) 0x80;
        assertThat(resolver.answer(ByteBuffer.wrap(answer))).as("an answer").isNull();
        assertThat(resolver.answer(ByteBuffer.wrap(new byte[11]))).isNull();
        assertThat(log).isEmpty();
    }

    /** The check as the command makes it, over this machine's socket tables. */
    private static NameResolver.Senders ofThisAccount() {
        return SameAccount.ofThisProcess(new ProcNetUdp(), uid -> {})::admitted;
    }

    @Test
    void aBurstOfLookupsIsAnsweredWholeThoughSomeSendersAreGone() throws Exception {
        senders = ofThisAccount();
        final byte[] question = question("a.example.org", A);
        final List<DatagramSocket> asking = new ArrayList<>();
        try {
            for (int i = 0; i < 200; i++) {
                asking.add(new DatagramSocket(0, udp.getAddress()));
            }
            final long since = System.nanoTime();
            for (int i = 0; i < 200; i++) {
                asking.get(i).send(new DatagramPacket(question, question.length, udp));
                if (i % 4 == 0) {
                    try (DatagramSocket gone = new DatagramSocket(0, udp.getAddress())) {
                        gone.send(new DatagramPacket(question, question.length, udp));
                    }
                }
            }
            for (final DatagramSocket each : asking) {
                each.setSoTimeout(5000);
                final DatagramPacket answer = new DatagramPacket(new byte[512], 512);
                each.receive(answer);
                assertThat(read(Arrays.copyOf(answer.getData(), answer.getLength())))
                        .isEqualTo("0 [127, 0, 0, 2]");
            }
            assertThat(Duration.ofNanos(System.nanoTime() - since))
                    .as("shorter than a client waits before it asks again")
                    .isLessThan(Duration.ofSeconds(5));
        } finally {
            asking.forEach(DatagramSocket::close);
        }
        assertThat(asked("b.example.org", A)).as("still answering").isEqualTo("3 none");
    }

    @Test
    void aSenderOfAnotherAccountOrNoneGetsNoAnswerAndNoLine() throws Exception {
        final long own =
                SameAccount.effectiveUid(
                        java.nio.file.Files.readString(java.nio.file.Path.of("/proc/self/status")));
        final byte[] question = question("a.example.org", A);
        for (final List<PeerOwners.Owner> found :
                List.of(
                        List.of(new PeerOwners.Owner(own + 1, true)),
                        List.<PeerOwners.Owner>of(),
                        List.of(
                                new PeerOwners.Owner(own, true),
                                new PeerOwners.Owner(own + 1, true)))) {
            senders = SameAccount.ofThisProcess((peer, local) -> found, uid -> {})::admitted;
            try (DatagramSocket other = new DatagramSocket(0, udp.getAddress())) {
                other.setSoTimeout(300);
                other.send(new DatagramPacket(question, question.length, udp));
                assertThatThrownBy(() -> other.receive(new DatagramPacket(new byte[512], 512)))
                        .as("%s", found)
                        .isInstanceOf(SocketTimeoutException.class);
            }
        }
        assertThat(log).isEmpty();
    }

    @Test
    void aSenderThatIsGoneIsDroppedWithoutALine() throws Exception {
        final CountDownLatch gone = new CountDownLatch(1);
        final CountDownLatch checked = new CountDownLatch(1);
        final NameResolver.Senders check = ofThisAccount();
        senders =
                (from, receiver) -> {
                    try {
                        gone.await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    final var admitted = check.admitted(from, receiver);
                    checked.countDown();
                    return admitted;
                };
        final byte[] question = question("a.example.org", A);
        try (DatagramSocket client = new DatagramSocket(0, udp.getAddress())) {
            client.send(new DatagramPacket(question, question.length, udp));
        }
        gone.countDown();
        checked.await();

        assertThat(asked("b.example.org", A)).as("the next one's").isEqualTo("3 none");
        assertThat(log).containsExactly("2026-11-14T09:00:00Z A b.example.org refused");
    }

    @Test
    void severalQuestionsAreAnsweredOverOneConnection() throws Exception {
        try (Socket client = connected()) {
            assertThat(read(over(client, question("a.example.org", A))))
                    .isEqualTo("0 [127, 0, 0, 2]");
            assertThat(read(over(client, question("b.example.org", A)))).isEqualTo("3 none");
        }
    }

    @Test
    void aConnectionThatAsksNothingIsClosedInTime() throws Exception {
        try (Socket client = connected()) {
            client.getOutputStream().write(0);
            assertThat(client.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void aConnectionOfAnotherAccountIsClosed() throws Exception {
        admitted = false;
        try (Socket client = connected()) {
            assertThat(client.getInputStream().read()).isEqualTo(-1);
        }
        assertThat(log).isEmpty();
    }

    private Socket connected() throws Exception {
        final Socket client = new Socket(tcp.getAddress(), tcp.getPort());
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
        return read(datagram(question(name, type)));
    }

    private byte[] datagram(final byte[] question) throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0, udp.getAddress())) {
            socket.setSoTimeout(5000);
            socket.send(new DatagramPacket(question, question.length, udp));
            final DatagramPacket answer = new DatagramPacket(new byte[512], 512);
            socket.receive(answer);
            return Arrays.copyOf(answer.getData(), answer.getLength());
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
