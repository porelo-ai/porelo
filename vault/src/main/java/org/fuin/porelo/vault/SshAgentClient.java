package org.fuin.porelo.vault;

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.WindowsCalls;
import org.jspecify.annotations.Nullable;

/**
 * Requests identities and signatures from an SSH agent: over its socket, on Windows over the named
 * pipe of Windows' own agent.
 */
public final class SshAgentClient {

    /** Windows' system and its administrators, one of which owns what its services make. */
    private static final Set<String> SYSTEM = Set.of("S-1-5-18", "S-1-5-32-544");

    /** How long a pipe without a free place is tried again. */
    private static final Duration BUSY = Duration.ofSeconds(2);

    /** How often it is. */
    private static final Duration LOOK = Duration.ofMillis(20);

    private final Path socketPath;

    private final @Nullable PipeOwner owner;

    private final Supplier<LimitFactors> limits;

    /** Names the account a pipe belongs to. */
    @FunctionalInterface
    interface PipeOwner {
        String of(Path pipe) throws IOException;
    }

    /**
     * Uses the given Unix socket, on Windows the given named pipe.
     *
     * @param socketPath The path from {@code SSH_AUTH_SOCK}.
     */
    public SshAgentClient(Path socketPath) {
        this(socketPath, () -> LimitFactors.DEFAULT);
    }

    /**
     * Uses the given Unix socket, on Windows the given named pipe, with the person's time factors.
     *
     * @param socketPath The path from {@code SSH_AUTH_SOCK}.
     * @param limits The factors, asked for only when a pipe has no free place and is tried again.
     */
    public SshAgentClient(final Path socketPath, final Supplier<LimitFactors> limits) {
        this(
                socketPath,
                HostSystem.current() == HostSystem.WINDOWS
                        ? pipe -> WindowsCalls.brought().security(pipe).owner()
                        : null,
                limits);
    }

    /** Takes who names a pipe's owner, for a test; {@code null} for a socket. */
    SshAgentClient(
            final Path socketPath,
            final @Nullable PipeOwner owner,
            final Supplier<LimitFactors> limits) {
        this.socketPath = socketPath;
        this.owner = owner;
        this.limits = limits;
    }

    /**
     * Returns the keys offered by the agent.
     *
     * @return Keys whose signing requests go back to this socket.
     */
    public List<AgentKey> identities() {
        final ByteBuffer reply =
                exchange(new byte[] {SshAgentServer.SSH_AGENTC_REQUEST_IDENTITIES});
        expect(reply, SshAgentServer.SSH_AGENT_IDENTITIES_ANSWER, "list identities");
        if (reply.remaining() < 4) {
            throw new SshProtocolException("Truncated agent identity count");
        }
        final int count = reply.getInt();
        if (count < 0 || count > reply.remaining() / 8) {
            throw new SshProtocolException("Implausible agent identity count");
        }
        final List<AgentKey> keys = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            final byte[] blob = SshWire.readString(reply);
            final String algorithm =
                    new String(
                            SshWire.readString(ByteBuffer.wrap(blob)), StandardCharsets.US_ASCII);
            final String comment = new String(SshWire.readString(reply), StandardCharsets.UTF_8);
            keys.add(new RemoteKey(blob, algorithm, comment));
        }
        exhausted(reply);
        return List.copyOf(keys);
    }

    /**
     * Selects the key with the given SHA256 fingerprint.
     *
     * @param fingerprint OpenSSH's {@code SHA256:} fingerprint, without Base64 padding.
     * @return The matching key.
     * @throws VaultException If the agent has no such key or refuses the request.
     */
    public AgentKey key(String fingerprint) {
        for (final AgentKey key : identities()) {
            if (fingerprint.equals(fingerprint(key.keyBlob()))) {
                return key;
            }
        }
        throw new VaultException("The SSH agent has no key with the requested SHA256 fingerprint");
    }

    private static String fingerprint(byte[] keyBlob) {
        try {
            return "SHA256:"
                    + Base64.getEncoder()
                            .withoutPadding()
                            .encodeToString(MessageDigest.getInstance("SHA-256").digest(keyBlob));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private byte[] sign(byte[] keyBlob, byte[] data, int flags) {
        if (13L + keyBlob.length + data.length > SshAgentServer.MAX_MESSAGE) {
            throw new SshProtocolException("Agent sign request exceeds the message limit");
        }
        try {
            final ByteArrayOutputStream request = new ByteArrayOutputStream();
            request.write(SshAgentServer.SSH_AGENTC_SIGN_REQUEST);
            SshWire.writeString(request, keyBlob);
            SshWire.writeString(request, data);
            request.write(ByteBuffer.allocate(4).putInt(flags).array());
            final ByteBuffer reply = exchange(request.toByteArray());
            return readSignature(reply);
        } catch (IOException ex) {
            throw new VaultException("Cannot encode the agent sign request", ex);
        }
    }

    static byte[] readSignature(ByteBuffer reply) {
        byte[] signature = null;
        boolean returned = false;
        try {
            expect(reply, SshAgentServer.SSH_AGENT_SIGN_RESPONSE, "sign");
            signature = SshWire.readString(reply);
            exhausted(reply);
            final ByteBuffer blob = ByteBuffer.wrap(signature);
            if (SshWire.readString(blob).length == 0 || blob.remaining() < 4) {
                throw new SshProtocolException("Empty agent signature");
            }
            final int length = blob.getInt();
            if (length <= 0 || length != blob.remaining()) {
                throw new SshProtocolException("Invalid agent signature length");
            }
            returned = true;
            return signature;
        } finally {
            java.util.Arrays.fill(reply.array(), (byte) 0);
            if (!returned && signature != null) java.util.Arrays.fill(signature, (byte) 0);
        }
    }

    /**
     * Opens the pipe and only then looks whose it is: while it is open, its name cannot go to a
     * pipe of another account. A pipe without a free place is tried again, the look as well, since
     * it takes a place of its own; nothing is sent before.
     */
    private RandomAccessFile opened(final PipeOwner named) throws IOException {
        final long since = System.nanoTime();
        while (true) {
            final RandomAccessFile pipe;
            try {
                pipe = new RandomAccessFile(socketPath.toString(), "rw");
            } catch (FileNotFoundException ex) {
                // Java's word for a taken place and for no pipe; the look tells them apart.
                looked(named, since);
                waited(since, ex);
                continue;
            }
            try {
                final String account = looked(named, since);
                if (!SYSTEM.contains(account)) {
                    throw new VaultException(
                            "The SSH agent's pipe belongs to "
                                    + account
                                    + " and not to the system");
                }
                return pipe;
            } catch (IOException | RuntimeException ex) {
                pipe.close();
                throw ex;
            }
        }
    }

    /** Asks who owns the pipe until it has a free place for the question. */
    private String looked(final PipeOwner named, final long since) throws IOException {
        while (true) {
            try {
                return named.of(socketPath);
            } catch (WindowsCalls.Busy ex) {
                waited(since, ex);
            }
        }
    }

    /** Waits a moment, or gives the pipe up once it was busy for too long. */
    private void waited(final long since, final IOException busy) throws IOException {
        final LimitFactors factors = limits.get();
        if (System.nanoTime() - since > factors.services(BUSY).toNanos()) {
            throw busy;
        }
        try {
            Thread.sleep(factors.polling(LOOK));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw busy;
        }
    }

    private ByteBuffer exchangeOverPipe(final byte[] request, final PipeOwner named) {
        try {
            try (RandomAccessFile pipe = opened(named)) {
                pipe.write(
                        ByteBuffer.allocate(4 + request.length)
                                .putInt(request.length)
                                .put(request)
                                .array());
                return reply(pipe);
            }
        } catch (IOException ex) {
            throw new VaultException("Cannot communicate with the SSH agent", ex);
        }
    }

    /** Reads one message; what came of one that is cut short is wiped. */
    static ByteBuffer reply(final DataInput from) throws IOException {
        final int length = from.readInt();
        if (length <= 0 || length > SshAgentServer.MAX_MESSAGE) {
            throw new SshProtocolException("Implausible agent message length " + length);
        }
        final byte[] read = new byte[length];
        try {
            from.readFully(read);
            return ByteBuffer.wrap(read);
        } catch (IOException ex) {
            java.util.Arrays.fill(read, (byte) 0);
            throw ex;
        }
    }

    private ByteBuffer exchange(byte[] request) {
        if (owner != null) {
            return exchangeOverPipe(request, owner);
        }
        ByteBuffer reply = null;
        boolean received = false;
        try {
            try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                channel.connect(UnixDomainSocketAddress.of(socketPath));
                final ByteBuffer frame = ByteBuffer.allocate(4 + request.length);
                frame.putInt(request.length).put(request).flip();
                while (frame.hasRemaining()) channel.write(frame);
                final ByteBuffer header = ByteBuffer.allocate(4);
                readFully(channel, header);
                final int length = header.flip().getInt();
                if (length <= 0 || length > SshAgentServer.MAX_MESSAGE) {
                    throw new SshProtocolException("Implausible agent message length " + length);
                }
                reply = ByteBuffer.allocate(length);
                readFully(channel, reply);
            }
            received = true;
            return java.util.Objects.requireNonNull(reply, "A complete exchange has a reply")
                    .flip();
        } catch (IOException ex) {
            throw new VaultException("Cannot communicate with the SSH agent", ex);
        } finally {
            if (!received && reply != null) java.util.Arrays.fill(reply.array(), (byte) 0);
        }
    }

    private static void readFully(SocketChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                throw new SshProtocolException("Truncated agent reply");
            }
        }
    }

    private static void expect(ByteBuffer reply, byte expected, String action) {
        final byte type = reply.get();
        if (type == SshAgentServer.SSH_AGENT_FAILURE) {
            exhausted(reply);
            throw new VaultException("The SSH agent refused to " + action);
        }
        if (type != expected) {
            throw new SshProtocolException(
                    "Unexpected agent reply type " + Byte.toUnsignedInt(type));
        }
    }

    private static void exhausted(ByteBuffer reply) {
        if (reply.hasRemaining()) {
            throw new SshProtocolException("Trailing data in the agent reply");
        }
    }

    private final class RemoteKey implements AgentKey {

        private final byte[] blob;

        private final String algorithm;

        private final String comment;

        private RemoteKey(byte[] blob, String algorithm, String comment) {
            this.blob = blob;
            this.algorithm = algorithm;
            this.comment = comment;
        }

        @Override
        public String comment() {
            return comment;
        }

        @Override
        public byte[] keyBlob() {
            return blob.clone();
        }

        @Override
        public String authorizedKeysLine() {
            return algorithm + " " + Base64.getEncoder().encodeToString(blob) + " " + comment;
        }

        @Override
        public byte[] sign(byte[] data, int flags) {
            return SshAgentClient.this.sign(blob, data, flags);
        }
    }
}
