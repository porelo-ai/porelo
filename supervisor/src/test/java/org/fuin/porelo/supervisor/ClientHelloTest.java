package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm where it is wrong: a connection is decided on by a name its server does not read, or a build
 * tool's connection is refused for the way its first message arrives.
 *
 * <p>The recorded messages are what each program sent to a listener on loopback: curl 8.18 with
 * OpenSSL 3.5, Node 18, and skopeo, a program in Go 1.25.
 */
class ClientHelloTest {

    private static final String NAME = "registry.example.org";

    private static byte[] recorded(final String client) throws Exception {
        if (client.equals("java")) {
            final SSLEngine engine = SSLContext.getDefault().createSSLEngine(NAME, 443);
            engine.setUseClientMode(true);
            final ByteBuffer sent = ByteBuffer.allocate(engine.getSession().getPacketBufferSize());
            engine.wrap(ByteBuffer.allocate(0), sent);
            return Arrays.copyOf(sent.array(), sent.position());
        }
        try (InputStream in =
                ClientHelloTest.class.getResourceAsStream("/client-hello/" + client + ".hex")) {
            return HexFormat.of()
                    .parseHex(
                            new String(in.readAllBytes(), StandardCharsets.US_ASCII)
                                    .replace("\n", ""));
        }
    }

    private static String name(final byte[] message) throws IOException {
        return ClientHello.read(new ByteArrayInputStream(message)).name();
    }

    @ParameterizedTest
    @ValueSource(strings = {"curl", "java", "node", "go"})
    void aRealClientsNameIsReadHoweverItsMessageIsSplit(final String client) throws Exception {
        final byte[] message = recorded(client);
        for (int at = 0; at <= message.length; at++) {
            final InputStream split =
                    new SequenceInputStream(
                            new ByteArrayInputStream(message, 0, at),
                            new ByteArrayInputStream(message, at, message.length - at));
            assertThat(ClientHello.read(split).name()).as("split at %s", at).isEqualTo(NAME);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"curl", "java", "node", "go"})
    void aMessageOverTwoRecordsIsOneAndNothingPastItIsTaken(final String client) throws Exception {
        final byte[] message = Arrays.copyOfRange(recorded(client), 5, recorded(client).length);
        for (int at = 1; at < message.length; at++) {
            final ByteArrayOutputStream records = new ByteArrayOutputStream();
            records.writeBytes(record(Arrays.copyOf(message, at)));
            records.writeBytes(record(Arrays.copyOfRange(message, at, message.length)));
            records.write(99);
            final InputStream in = new ByteArrayInputStream(records.toByteArray());

            assertThat(ClientHello.read(in).name()).as("split at %s", at).isEqualTo(NAME);
            assertThat(in.read()).as("the byte behind it").isEqualTo(99);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"curl", "java", "node", "go"})
    void aMessageCutOffAnywhereIsRefused(final String client) throws Exception {
        final byte[] message = recorded(client);
        for (int at = 0; at < message.length; at++) {
            final byte[] cut = Arrays.copyOf(message, at);
            assertThatThrownBy(() -> name(cut)).as("cut at %s", at).isInstanceOf(Refusal.class);
        }
    }

    @Test
    void aNameIsReadInLowerCaseWithoutItsLastDot() throws Exception {
        assertThat(name(record(hello(names(entry("API.Example.org."))))))
                .isEqualTo("api.example.org");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                ".",
                "127.0.0.1",
                "2130706433",
                "0x7f.1",
                "example.0x7f000001",
                "::1",
                "[::1]",
                "example.org\0",
                "example.org\0.example.com",
                "example.org/",
                "example.org:443",
                "example.org ",
                "example.org..",
                "a..example.org",
                "ex\u00e4mple.org"
            })
    void whatIsNoHostNameIsRefused(final String name) {
        assertThatThrownBy(() -> name(record(hello(names(entry(name))))))
                .isInstanceOf(Refusal.class)
                .hasMessage("the server it names is no host name");
    }

    @Test
    void twoNamesAreRefusedInOneExtensionAndInTwo() {
        final byte[] one = entry("a.example.org");
        final byte[] two = entry("b.example.org");

        assertThatThrownBy(() -> name(record(hello(names(joined(one, two))))))
                .hasMessageContaining("more than once");
        assertThatThrownBy(() -> name(record(hello(joined(names(one), names(two))))))
                .hasMessageContaining("more than once");
    }

    @Test
    void aMessageWithoutANameIsRefused() {
        assertThatThrownBy(() -> name(record(hello(new byte[0])))).hasMessage("it names no server");
        assertThatThrownBy(() -> name(record(hello(names(new byte[0])))))
                .hasMessage("it names no server");
    }

    @Test
    void lengthsThatDisagreeAreRefused() {
        final byte[] good = hello(names(entry("a.example.org")));
        // The message longer than it says, and an extension's list shorter than its extension.
        final byte[] longer = joined(good, new byte[] {0});
        final byte[] list = joined(sized(2, entry("a.example.org")), new byte[] {0});

        assertThatThrownBy(() -> name(record(longer))).hasMessageContaining("disagree");
        assertThatThrownBy(() -> name(record(hello(joined(new byte[2], sized(2, list))))))
                .hasMessageContaining("disagree");
        for (int at = 4 + 34; at < good.length; at++) {
            final byte[] grown = good.clone();
            grown[at] = (byte) 0xff;
            try {
                assertThat(name(record(grown))).as("a changed byte at %s", at).isNotNull();
            } catch (final IOException ex) {
                assertThat(ex).as("a changed byte at %s", at).isInstanceOf(Refusal.class);
            }
        }
    }

    @Test
    void whatIsNoTlsIsRefusedByItsFirstByte() {
        assertThatThrownBy(() -> name("GET / HTTP/1.1\r\n".getBytes(StandardCharsets.US_ASCII)))
                .hasMessage("it is no TLS");
    }

    @Test
    void aMessageThatNeverEndsIsRefusedAtItsBound() {
        final ByteArrayOutputStream endless = new ByteArrayOutputStream();
        endless.writeBytes(record(new byte[] {1, 0, (byte) 0xff, (byte) 0xf0}));
        for (int i = 0; i < 100; i++) {
            endless.writeBytes(record(new byte[1000]));
        }
        final ByteArrayInputStream in = new ByteArrayInputStream(endless.toByteArray());

        assertThatThrownBy(() -> ClientHello.read(in)).hasMessageContaining("larger than 64 KiB");
        assertThat(endless.size() - in.available()).as("read").isLessThanOrEqualTo(64 * 1024);
    }

    static byte[] record(final byte[] piece) {
        return joined(new byte[] {22, 3, 1}, sized(2, piece));
    }

    static byte[] hello(final byte[] extensions) {
        final byte[] body =
                joined(
                        new byte[] {3, 3},
                        new byte[32],
                        new byte[] {0, 0, 2, 0x13, 1, 1, 0},
                        sized(2, extensions));
        return joined(new byte[] {1}, sized(3, body));
    }

    static byte[] names(final byte[] entries) {
        return joined(new byte[2], sized(2, sized(2, entries)));
    }

    static byte[] entry(final String name) {
        return joined(new byte[1], sized(2, name.getBytes(StandardCharsets.ISO_8859_1)));
    }

    private static byte[] sized(final int bytes, final byte[] content) {
        final byte[] length = new byte[bytes];
        for (int i = 0; i < bytes; i++) {
            length[i] = (byte) (content.length >> 8 * (bytes - 1 - i));
        }
        return joined(length, content);
    }

    private static byte[] joined(final byte[]... parts) {
        final ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (final byte[] part : parts) {
            all.writeBytes(part);
        }
        return all.toByteArray();
    }
}
