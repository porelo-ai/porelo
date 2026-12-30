package org.fuin.porelo.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.DataInputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.WindowsCalls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests that agent input cannot choose another key or turn a frame length into an allocation. */
@Timeout(15)
class SshAgentClientTest {

    private static final String SERVER =
            "the agent that answers is Porelo's own for a task, a socket with modes of POSIX";

    private final SigningKey key = SigningKey.generate("porelo-test");

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void erasesTheSignatureReplyOnSuccessAndMalformedInput(boolean trailing) {
        final byte[] signed = SshWire.ed25519SignatureBlob(new byte[64]);
        final var reply = java.nio.ByteBuffer.allocate(5 + signed.length + (trailing ? 1 : 0));
        reply.put(SshAgentServer.SSH_AGENT_SIGN_RESPONSE).putInt(signed.length).put(signed);
        if (trailing) reply.put((byte) 23);
        reply.flip();
        if (trailing) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> SshAgentClient.readSignature(reply))
                    .as("a malformed reply cannot release a signature")
                    .isInstanceOf(SshProtocolException.class);
        } else {
            assertThat(SshAgentClient.readSignature(reply))
                    .as("the caller receives a separate usable signature")
                    .isEqualTo(signed);
        }
        assertThat(reply.array())
                .as("the transport's signature bytes are cleared on every path")
                .containsOnly((byte) 0);
    }

    // Harm: a program that took the free name of Windows' agent learns what is signed.
    @Test
    void aPipeOfAnotherAccountIsSentNothing(@TempDir Path dir) throws Exception {
        final Path pipe = Files.writeString(dir.resolve("pipe"), "");
        final SshAgentClient client =
                new SshAgentClient(
                        pipe, asked -> "S-1-5-21-1-2-3-1002", () -> LimitFactors.DEFAULT);

        assertThatThrownBy(client::identities)
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("belongs to S-1-5-21-1-2-3-1002 and not to the system");
        assertThat(pipe).as("nothing was sent").isEmptyFile();
    }

    // Harm: signing fails whenever Windows' agent has no free place at that moment.
    @Test
    void aBusyPipeIsTriedAgainAndTheOwnerIsAskedOnceItIsOpen(@TempDir Path dir) throws Exception {
        final Path pipe = dir.resolve("later").resolve("pipe");
        final AtomicInteger asked = new AtomicInteger();
        final SshAgentClient client =
                new SshAgentClient(
                        pipe,
                        named -> {
                            switch (asked.incrementAndGet()) {
                                case 1 -> throw new WindowsCalls.Busy("busy");
                                case 3 -> Files.createDirectory(named.getParent());
                                case 4 -> throw new WindowsCalls.Busy("busy for the question");
                                case 5 ->
                                        assertThat(named)
                                                .as("open, and nothing sent yet")
                                                .isEmptyFile();
                                default -> {
                                    // Taken by another program before it is opened.
                                }
                            }
                            return "S-1-5-18";
                        },
                        () -> LimitFactors.DEFAULT);

        assertThatThrownBy(client::identities)
                .as("the stand-in takes the request and says nothing")
                .hasCauseInstanceOf(java.io.EOFException.class);
        assertThat(asked).hasValue(5);
        assertThat(pipe)
                .as("one request, never a second")
                .hasBinaryContent(new byte[] {0, 0, 0, 1, 11});
    }

    @Test
    void aPipeThatStaysBusyIsGivenUpAndAnyOtherErrorIsToldAtOnce(@TempDir Path dir) {
        final AtomicInteger asked = new AtomicInteger();
        final long from = System.nanoTime();

        assertThatThrownBy(
                        new SshAgentClient(
                                        dir.resolve("pipe"),
                                        named -> {
                                            asked.incrementAndGet();
                                            throw new WindowsCalls.Busy("busy");
                                        },
                                        () -> LimitFactors.parse("services=0.1"))
                                ::identities)
                .isInstanceOf(VaultException.class);
        assertThat(asked).hasValueGreaterThan(1);
        assertThat(Duration.ofNanos(System.nanoTime() - from)).isLessThan(Duration.ofSeconds(2));

        asked.set(0);
        assertThatThrownBy(
                        new SshAgentClient(
                                        dir.resolve("pipe"),
                                        named -> {
                                            asked.incrementAndGet();
                                            throw new java.io.IOException("not there");
                                        },
                                        () -> LimitFactors.DEFAULT)
                                ::identities)
                .isInstanceOf(VaultException.class);
        assertThat(asked).hasValue(1);
    }

    // Harm: the same on Windows itself, whose question for the owner takes a place of its own.
    @Test
    @EnabledOnOs(value = OS.WINDOWS, disabledReason = "asks Windows itself")
    void aPipeWhoseFreePlaceIsTakenForAMomentAnswers(@TempDir Path dir) throws Exception {
        final String name = "porelo-test-" + java.util.UUID.randomUUID();
        final Path script =
                Files.writeString(
                        dir.resolve("pipe.ps1"),
                        """
                        $rights = New-Object System.IO.Pipes.PipeSecurity
                        $me = [System.Security.Principal.WindowsIdentity]::GetCurrent().User
                        $rights.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule($me, "FullControl", "Allow")))
                        $rights.SetAccessRuleProtection($true, $false)
                        $pipe = New-Object System.IO.Pipes.NamedPipeServerStream("%s", "InOut", 2, "Byte", "None", 0, 0, $rights)
                        [Console]::Out.WriteLine("ready")
                        while ($true) {
                            $pipe.WaitForConnection()
                            $asked = New-Object byte[] 5
                            if ($pipe.Read($asked, 0, 5) -eq 5) { break }
                            $pipe.Disconnect()
                        }
                        $pipe.Write([byte[]](0, 0, 0, 5, 12, 0, 0, 0, 0), 0, 9)
                        $pipe.WaitForPipeDrain()
                        """
                                .formatted(name));
        // One place for the call and one for the question, each served by a program.
        // Protected rights, as the real agent's pipe has them: Windows refuses to read others.
        final Process server = serving(script);
        final Process other = serving(script);
        try {
            assertThat(server.inputReader().readLine()).isEqualTo("ready");
            assertThat(other.inputReader().readLine()).isEqualTo("ready");
            final String path = "\\\\.\\pipe\\" + name;
            final java.io.RandomAccessFile first = new java.io.RandomAccessFile(path, "rw");
            Thread.ofVirtual()
                    .start(
                            () -> {
                                try (first) {
                                    Thread.sleep(500);
                                } catch (java.io.IOException | InterruptedException ex) {
                                    throw new IllegalStateException(ex);
                                }
                            });

            assertThat(
                            new SshAgentClient(
                                            Path.of(path),
                                            pipe -> {
                                                WindowsCalls.brought().security(pipe);
                                                return "S-1-5-18";
                                            },
                                            () -> LimitFactors.DEFAULT)
                                    .identities())
                    .isEmpty();
        } finally {
            server.destroyForcibly();
            other.destroyForcibly();
        }
    }

    private static Process serving(final Path script) throws java.io.IOException {
        return new ProcessBuilder(
                        "powershell",
                        "-NoProfile",
                        "-ExecutionPolicy",
                        "Bypass",
                        "-File",
                        script.toString())
                .redirectErrorStream(true)
                .start();
    }

    @Test
    void whatCameOfAReplyCutShortIsWiped() {
        final java.util.concurrent.atomic.AtomicReference<byte[]> taken =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.io.InputStream cut =
                new java.io.ByteArrayInputStream(new byte[] {0, 0, 0, 9, 7, 7, 7}) {
                    @Override
                    public synchronized int read(final byte[] into, final int at, final int most) {
                        if (into.length == 9) {
                            taken.set(into);
                        }
                        return super.read(into, at, most);
                    }
                };

        assertThatThrownBy(() -> SshAgentClient.reply(new DataInputStream(cut)))
                .isInstanceOf(java.io.EOFException.class);
        assertThat(taken.get()).hasSize(9).containsOnly((byte) 0);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = SERVER)
    void selects_the_requested_key_among_several_identities(@TempDir Path dir) throws Exception {
        final SigningKey other = SigningKey.generate("other");
        try (SshAgentServer server =
                new SshAgentServer(dir.resolve("agent.sock"), List.of(other, key))) {
            Thread.ofVirtual().start(server);
            final SshAgentClient client = new SshAgentClient(server.socketPath());
            assertThat(client.identities()).as("all offered keys").hasSize(2);
            final AgentKey selected = client.key(fingerprint(key));
            final byte[] data = "exact bytes".getBytes(StandardCharsets.UTF_8);

            assertThat(selected.keyBlob())
                    .as("selection uses the SHA256 fingerprint")
                    .isEqualTo(key.keyBlob());
            assertThat(key.verify(data, selected.sign(data, 0)))
                    .as("the selected key signed")
                    .isTrue();
        }
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = SERVER)
    void refuses_an_agent_without_the_requested_key(@TempDir Path dir) throws Exception {
        try (SshAgentServer server = new SshAgentServer(dir.resolve("agent.sock"), List.of())) {
            Thread.ofVirtual().start(server);
            assertThatThrownBy(() -> new SshAgentClient(server.socketPath()).key(fingerprint(key)))
                    .as("an absent key must never fall back to another identity")
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("no key");
        }
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = SERVER)
    void reports_a_refused_signature(@TempDir Path dir) throws Exception {
        try (SshAgentServer server =
                new SshAgentServer(dir.resolve("agent.sock"), List.of(key)) {
                    @Override
                    byte[] handle(byte[] request) {
                        return request[0] == SSH_AGENTC_SIGN_REQUEST
                                ? new byte[] {SSH_AGENT_FAILURE}
                                : super.handle(request);
                    }
                }) {
            Thread.ofVirtual().start(server);
            final AgentKey selected = new SshAgentClient(server.socketPath()).key(fingerprint(key));
            assertThatThrownBy(() -> selected.sign(new byte[] {1}, 0))
                    .as("a confirmation refusal must reach the caller")
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("refused");
        }
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = SERVER)
    void produces_the_same_sshsig_as_openssh_and_verifies_there(@TempDir Path dir)
            throws Exception {
        try (SshAgentServer server = new SshAgentServer(dir.resolve("agent.sock"), List.of(key))) {
            Thread.ofVirtual().start(server);
            final AgentKey selected = new SshAgentClient(server.socketPath()).key(fingerprint(key));
            final byte[] message = "a message with UTF-8: é\n".getBytes(StandardCharsets.UTF_8);
            final String signature = SshSignature.sign(selected, message, "porelo-vault");
            final Path publicKey = dir.resolve("identity.pub");
            Files.writeString(publicKey, key.authorizedKeysLine());
            final ProcessBuilder sign =
                    new ProcessBuilder(
                            "ssh-keygen",
                            "-Y",
                            "sign",
                            "-f",
                            publicKey.toString(),
                            "-n",
                            "porelo-vault");
            sign.environment().put("SSH_AUTH_SOCK", server.socketPath().toString());
            final Process signing = sign.redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (var input = signing.getOutputStream()) {
                input.write(message);
            }
            final String openssh =
                    new String(signing.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(signing.waitFor()).as("ssh-keygen signing exit").isZero();
            assertThat(signature.equals(openssh)).as("SSHSIG bytes match OpenSSH").isTrue();

            final Path signatureFile = dir.resolve("message.sig");
            final Path allowed = dir.resolve("allowed_signers");
            Files.writeString(signatureFile, signature);
            Files.writeString(allowed, "person " + key.authorizedKeysLine() + "\n");
            final Process verifying =
                    new ProcessBuilder(
                                    "ssh-keygen",
                                    "-Y",
                                    "verify",
                                    "-f",
                                    allowed.toString(),
                                    "-I",
                                    "person",
                                    "-n",
                                    "porelo-vault",
                                    "-s",
                                    signatureFile.toString())
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
            try (var input = verifying.getOutputStream()) {
                input.write(message);
            }
            assertThat(verifying.waitFor())
                    .as("ssh-keygen verifies the agent's signature")
                    .isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 262145, Integer.MAX_VALUE})
    void refuses_unbounded_reply_frames(int length, @TempDir Path dir) throws Exception {
        withReply(
                dir,
                ByteBuffer.allocate(4).putInt(length).array(),
                client ->
                        assertThatThrownBy(client::identities)
                                .as("frame length is bounded before allocation")
                                .isInstanceOf(SshProtocolException.class));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "0000",
                "000000050c00",
                "000000010c",
                "000000050cffffffff",
                "000000050c00000001",
                "000000020500",
                "000000010e"
            })
    void refuses_truncated_or_malformed_replies(String reply, @TempDir Path dir) throws Exception {
        withReply(
                dir,
                java.util.HexFormat.of().parseHex(reply),
                client ->
                        assertThatThrownBy(client::identities)
                                .as("malformed replies are never an empty key list")
                                .isInstanceOf(SshProtocolException.class));
    }

    @Test
    void accepts_a_fragmented_empty_identity_list(@TempDir Path dir) throws Exception {
        withReply(
                dir,
                java.util.HexFormat.of().parseHex("000000050c00000000"),
                client ->
                        assertThat(client.identities())
                                .as("zero identities is a valid answer")
                                .isEmpty());
    }

    static String fingerprint(AgentKey key) throws Exception {
        return "SHA256:"
                + Base64.getEncoder()
                        .withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key.keyBlob()));
    }

    private static void withReply(Path dir, byte[] reply, Consumer<SshAgentClient> assertion)
            throws Exception {
        final Path socket = dir.resolve("agent.sock");
        // An ordinary thread: on Windows a virtual one can miss what arrives on a new socket that
        // got the number of one closed just before.
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
                var executor = Executors.newSingleThreadExecutor()) {
            server.bind(UnixDomainSocketAddress.of(socket));
            final var peer =
                    executor.submit(
                            () -> {
                                try (var channel = server.accept()) {
                                    final var input =
                                            new DataInputStream(Channels.newInputStream(channel));
                                    input.readNBytes(input.readInt());
                                    final var output = Channels.newOutputStream(channel);
                                    for (byte value : reply) {
                                        output.write(value);
                                        output.flush();
                                    }
                                }
                                return null;
                            });
            // Over the socket on every system: the replies are read alike.
            assertion.accept(new SshAgentClient(socket, null, () -> LimitFactors.DEFAULT));
            peer.get(5, TimeUnit.SECONDS);
        }
    }
}
