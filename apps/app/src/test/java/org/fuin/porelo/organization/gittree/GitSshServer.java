package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.jspecify.annotations.Nullable;

/** A git server over ssh on this computer alone: serves one repository to one key. */
final class GitSshServer implements AutoCloseable {

    private final SshServer server;

    private final String hostKey;

    private GitSshServer(final SshServer server, final String hostKey) {
        this.server = server;
        this.hostKey = hostKey;
    }

    /**
     * Starts a server on a free port.
     *
     * @param repository The repository, whatever a client asks for.
     * @param publicKey The file of the only key let in, of no Ed25519: that needs a further
     *     library.
     */
    static GitSshServer serving(final Path repository, final Path publicKey) throws Exception {
        final KeyPair host = pair();
        final PublicKey person =
                AuthorizedKeyEntry.parseAuthorizedKeyEntry(Files.readString(publicKey))
                        .resolvePublicKey(null, PublicKeyEntryResolver.FAILING);
        final SshServer server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(KeyPairProvider.wrap(host));
        server.setPublickeyAuthenticator((user, key, session) -> KeyUtils.compareKeys(key, person));
        server.setCommandFactory((channel, asked) -> new Upload(repository.toString()));
        server.start();
        return new GitSshServer(server, PublicKeyEntry.toString(host.getPublic()));
    }

    private static KeyPair pair() throws GeneralSecurityException {
        final KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
        keys.initialize(new ECGenParameterSpec("secp256r1"));
        return keys.generateKeyPair();
    }

    /** Returns the repository's address. */
    String address() {
        return "ssh://git@127.0.0.1:%d/acme/porelo".formatted(server.getPort());
    }

    /** Returns a line that names this server's own key. */
    String known() {
        return known(hostKey);
    }

    /** Returns a line that names a key this server does not hold. */
    String knownOtherwise() throws GeneralSecurityException {
        return known(PublicKeyEntry.toString(pair().getPublic()));
    }

    private String known(final String key) {
        return "[127.0.0.1]:%d %s\n".formatted(server.getPort(), key);
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    /** Runs git's own half of a fetch for one channel. */
    private static final class Upload implements Command {

        private final String repository;
        private @Nullable InputStream in;
        private @Nullable OutputStream out;
        private @Nullable OutputStream err;
        private @Nullable ExitCallback exit;
        private @Nullable Process process;

        private Upload(final String repository) {
            this.repository = repository;
        }

        @Override
        public void setInputStream(final InputStream in) {
            this.in = in;
        }

        @Override
        public void setOutputStream(final OutputStream out) {
            this.out = out;
        }

        @Override
        public void setErrorStream(final OutputStream err) {
            this.err = err;
        }

        @Override
        public void setExitCallback(final ExitCallback callback) {
            this.exit = callback;
        }

        @Override
        public void start(final ChannelSession channel, final Environment environment)
                throws IOException {
            final Process git = new ProcessBuilder("git", "upload-pack", repository).start();
            process = git;
            copied(in, git.getOutputStream(), true);
            final Thread answers = copied(git.getInputStream(), out, false);
            final Thread errors = copied(git.getErrorStream(), err, false);
            final ExitCallback ended = exit;
            Thread.ofPlatform()
                    .daemon()
                    .start(
                            () -> {
                                try {
                                    final int code = git.waitFor();
                                    answers.join();
                                    errors.join();
                                    if (ended != null) {
                                        ended.onExit(code);
                                    }
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            });
        }

        private static Thread copied(
                final @Nullable InputStream from,
                final @Nullable OutputStream to,
                final boolean ends) {
            return Thread.ofPlatform()
                    .daemon()
                    .start(
                            () -> {
                                if (from == null || to == null) {
                                    return;
                                }
                                try {
                                    final byte[] buffer = new byte[8192];
                                    for (int read = from.read(buffer);
                                            read >= 0;
                                            read = from.read(buffer)) {
                                        to.write(buffer, 0, read);
                                        to.flush();
                                    }
                                    if (ends) {
                                        to.close();
                                    }
                                } catch (final IOException ex) {
                                    // The other side has ended, which its exit code says.
                                }
                            });
        }

        @Override
        public void destroy(final ChannelSession channel) {
            if (process != null) {
                process.destroy();
            }
        }
    }
}
