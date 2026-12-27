package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.server.SshServer;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the system's own program reads of a real ssh server on this computer. */
class HostKeysOfAServerTest {

    private static final CommandRunner RUNNER = new BoundedCommandRunner(Duration.ofSeconds(60));

    /** Runs the ssh of this system where the one of Windows is named. */
    private static final CommandRunner SSH =
            command -> {
                final List<String> words = new ArrayList<>(command.arguments());
                words.set(0, PinnedHostSsh.program());
                return RUNNER.run(command.withArguments(words));
            };

    @TempDir private Path folder;

    private static HostKeys.Scan asWindows(final String host) {
        return HostKeys.scan(SSH, () -> LimitFactors.DEFAULT, host, HostSystem.WINDOWS);
    }

    /** Scans with temporary files in a folder whose name holds what ssh takes for a token. */
    private HostKeys.Scan amongPercentSigns(final String host) throws Exception {
        final String before = System.getProperty("java.io.tmpdir");
        System.setProperty(
                "java.io.tmpdir",
                Files.createDirectories(folder.resolve("100%h of it")).toString());
        try {
            return asWindows(host);
        } finally {
            System.setProperty("java.io.tmpdir", before);
        }
    }

    private static KeyPair pair(final String algorithm, final int size) throws Exception {
        final KeyPairGenerator keys = KeyPairGenerator.getInstance(algorithm);
        keys.initialize(size);
        return keys.generateKeyPair();
    }

    // Harm: no key of a host is read, or one that is not the host's.
    @Test
    void itsKeysAreReadAsTheSystemReadsThemAndAsWindowsDoes() throws Exception {
        final KeyPair ecdsa = pair("EC", 256);
        final KeyPair rsa = pair("RSA", 2048);
        try (SshServer server = SshServer.setUpDefaultServer()) {
            server.setHost("127.0.0.1");
            server.setPort(0);
            server.setKeyPairProvider(KeyPairProvider.wrap(ecdsa, rsa));
            server.start();
            final String host = "127.0.0.1:" + server.getPort();

            for (final HostKeys.Scan scan :
                    List.of(
                            HostKeys.scan(
                                    RUNNER, () -> LimitFactors.DEFAULT, host, HostSystem.current()),
                            amongPercentSigns(host))) {
                assertThat(scan.unread()).isNull();
                assertThat(scan.offered())
                        .extracting(HostKeys.Offered::line)
                        .containsExactlyInAnyOrder(
                                line(server, PublicKeyEntry.toString(ecdsa.getPublic())),
                                line(server, PublicKeyEntry.toString(rsa.getPublic())));
            }
        }
    }

    private static String line(final SshServer server, final String key) {
        return "[127.0.0.1]:" + server.getPort() + " " + key;
    }

    @Test
    void aClosedPortIsNamedInTheWordsOfSsh() throws Exception {
        final int closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }

        final HostKeys.Scan scan = asWindows("127.0.0.1:" + closed);

        assertThat(scan.offered()).isEmpty();
        assertThat(scan.unread()).startsWith("ssh said: ").contains("Connection refused");
    }
}
