package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * The first message of a TLS client, read for the server name it gives in the clear. Nothing is
 * decrypted.
 *
 * <p>Read strictly: a message whose lengths disagree, or that names two servers, could be read
 * otherwise by the server it is passed on to, and is refused.
 *
 * @param name The server name, in lower case and without a last dot.
 */
record ClientHello(String name) {

    /** The largest first message taken, in bytes, its records' heads included. */
    static final int LIMIT = FirstBytes.LIMIT;

    private static final int HANDSHAKE = 22;

    private static final int CLIENT_HELLO = 1;

    /** The largest piece of a message one record holds. */
    private static final int LARGEST_RECORD = 1 << 14;

    private static final int SERVER_NAME = 0;

    private static final int HOST_NAME = 0;

    /**
     * Reads the message, from as many records as it was split over, and not one byte past it.
     *
     * @param in Where the client's bytes come from.
     * @return The message.
     * @throws Refusal If it is no TLS, does not hold together, or names no server.
     * @throws IOException If reading failed.
     */
    static ClientHello read(InputStream in) throws IOException {
        return new ClientHello(name(message(in)));
    }

    /** Puts the message together, and returns what follows its type and length. */
    private static ByteBuffer message(InputStream in) throws IOException {
        final ByteArrayOutputStream message = new ByteArrayOutputStream();
        int taken = 0;
        while (true) {
            final int type = in.read();
            if (type < 0) {
                throw new Refusal(taken == 0 ? "it sent nothing" : "its first message was cut off");
            }
            if (type != HANDSHAKE) {
                throw new Refusal(taken == 0 ? "it is no TLS" : disagree());
            }
            final byte[] head = exactly(in, 4);
            final int length = (head[2] & 0xff) << 8 | head[3] & 0xff;
            if (head[0] != 3) {
                throw new Refusal("it is no TLS");
            }
            if (length == 0 || length > LARGEST_RECORD) {
                throw new Refusal(disagree());
            }
            taken += 5 + length;
            if (taken > LIMIT) {
                throw new Refusal(tooLarge());
            }
            message.writeBytes(exactly(in, length));
            final byte[] all = message.toByteArray();
            if (all[0] != CLIENT_HELLO) {
                throw new Refusal("its first message is no client hello");
            }
            if (all.length >= 4) {
                final int whole =
                        4 + ((all[1] & 0xff) << 16 | (all[2] & 0xff) << 8 | all[3] & 0xff);
                if (whole > LIMIT) {
                    throw new Refusal(tooLarge());
                }
                if (all.length > whole) {
                    throw new Refusal(disagree());
                }
                if (all.length == whole) {
                    return ByteBuffer.wrap(all, 4, whole - 4).slice();
                }
            }
        }
    }

    private static String name(ByteBuffer hello) throws Refusal {
        skip(hello, 2 + 32);
        // The session, the ciphers and the compressions, each behind its length.
        part(hello, 1);
        part(hello, 2);
        part(hello, 1);
        final ByteBuffer extensions =
                hello.hasRemaining() ? part(hello, 2) : ByteBuffer.allocate(0);
        ended(hello);
        @Nullable String name = null;
        while (extensions.hasRemaining()) {
            final int type = number(extensions, 2);
            final ByteBuffer extension = part(extensions, 2);
            if (type != SERVER_NAME) {
                continue;
            }
            if (name != null) {
                throw new Refusal(twice());
            }
            name = only(extension);
        }
        if (name == null) {
            throw new Refusal("it names no server");
        }
        return name;
    }

    /** The one name of a server name extension. */
    private static String only(ByteBuffer extension) throws Refusal {
        final ByteBuffer list = part(extension, 2);
        ended(extension);
        if (!list.hasRemaining()) {
            throw new Refusal("it names no server");
        }
        final int type = number(list, 1);
        final ByteBuffer entry = part(list, 2);
        if (list.hasRemaining()) {
            throw new Refusal(twice());
        }
        final String name =
                type == HOST_NAME
                        ? HostName.plain(StandardCharsets.ISO_8859_1.decode(entry).toString())
                        : null;
        if (name == null) {
            throw new Refusal("the server it names is no host name");
        }
        return name;
    }

    private static byte[] exactly(InputStream in, int length) throws IOException {
        final byte[] read = in.readNBytes(length);
        if (read.length < length) {
            throw new Refusal("its first message was cut off");
        }
        return read;
    }

    private static int number(ByteBuffer from, int bytes) throws Refusal {
        if (from.remaining() < bytes) {
            throw new Refusal(disagree());
        }
        int number = 0;
        for (int i = 0; i < bytes; i++) {
            number = number << 8 | from.get() & 0xff;
        }
        return number;
    }

    /** Takes what a length of so many bytes stands before. */
    private static ByteBuffer part(ByteBuffer from, int lengthBytes) throws Refusal {
        final int length = number(from, lengthBytes);
        if (from.remaining() < length) {
            throw new Refusal(disagree());
        }
        final ByteBuffer part = from.slice(from.position(), length);
        from.position(from.position() + length);
        return part;
    }

    private static void skip(ByteBuffer from, int bytes) throws Refusal {
        if (from.remaining() < bytes) {
            throw new Refusal(disagree());
        }
        from.position(from.position() + bytes);
    }

    private static void ended(ByteBuffer part) throws Refusal {
        if (part.hasRemaining()) {
            throw new Refusal(disagree());
        }
    }

    private static String disagree() {
        return "the lengths in its first message disagree";
    }

    private static String twice() {
        return "it names a server more than once";
    }

    private static String tooLarge() {
        return "its first message is larger than " + LIMIT / 1024 + " KiB";
    }
}
