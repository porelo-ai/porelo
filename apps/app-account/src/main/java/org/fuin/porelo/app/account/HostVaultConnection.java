package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.vault.ForgetHostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.HostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.KeepHostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.NotAHostVault;
import org.fuin.porelo.contracts.daemon.vault.OtherVaultKey;
import org.fuin.porelo.contracts.daemon.vault.ReadHostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.VaultClient;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.core.process.SocketClients;
import org.fuin.porelo.vault.VaultException;

/** Asks the owner over the account's owner-only daemon socket. */
public final class HostVaultConnection implements HostVaultAccess {
    private final Path socket;

    private final String vault;

    /** How long the daemon has to answer one call, at the services factor 1.0. */
    static final java.time.Duration TIMEOUT = java.time.Duration.ofSeconds(5);

    private final java.util.function.Supplier<java.time.Duration> timeout;

    private final java.util.function.Predicate<java.nio.channels.SocketChannel> ownUid;

    /**
     * Creates the connection, which admits only a daemon of this account.
     *
     * @param socket The daemon's socket.
     * @param vault The vault's file.
     */
    public HostVaultConnection(Path socket, Path vault) {
        this(socket, vault, TIMEOUT);
    }

    HostVaultConnection(Path socket, Path vault, java.time.Duration timeout) {
        this(
                socket,
                vault,
                timeout,
                channel -> org.fuin.porelo.core.process.SocketPeer.read(channel).sameUser());
    }

    HostVaultConnection(
            Path socket,
            Path vault,
            java.time.Duration timeout,
            java.util.function.Predicate<java.nio.channels.SocketChannel> ownUid) {
        this(socket, vault.toAbsolutePath().normalize().toString(), () -> timeout, ownUid);
    }

    private HostVaultConnection(
            Path socket,
            String vault,
            java.util.function.Supplier<java.time.Duration> timeout,
            java.util.function.Predicate<java.nio.channels.SocketChannel> ownUid) {
        this.socket = socket;
        this.vault = vault;
        this.timeout = timeout;
        this.ownUid = ownUid;
    }

    /**
     * Returns this connection waiting {@link #TIMEOUT} times the services factor for each answer.
     *
     * @param limits The account's factors, asked for at the first call, so a command that never
     *     calls the daemon never reads them.
     * @return The connection.
     */
    @Override
    public HostVaultConnection following(
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits) {
        return new HostVaultConnection(socket, vault, () -> limits.get().services(TIMEOUT), ownUid);
    }

    /**
     * Returns how long the daemon has to answer one call.
     *
     * @return The wait.
     */
    java.time.Duration timeout() {
        return timeout.get();
    }

    @Override
    public void keep(byte[] share) {
        final String encoded = Base64.getEncoder().encodeToString(share);
        call(
                (daemon, limits) ->
                        daemon.keepHostVaultShare(
                                new KeepHostVaultShareRequest(vault, encoded), limits));
    }

    @Override
    public boolean isOpen() {
        refuseLinks();
        return Files.exists(socket, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && call((daemon, limits) ->
                                daemon.hostVaultShare(new HostVaultShareRequest(vault), limits))
                        .open();
    }

    @Override
    public byte[] share() {
        final String encoded =
                call((daemon, limits) ->
                                daemon.readHostVaultShare(
                                        new ReadHostVaultShareRequest(vault), limits))
                        .share();
        try {
            final byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length != 32) {
                java.util.Arrays.fill(bytes, (byte) 0);
                throw new VaultException("The daemon returned an invalid host vault share");
            }
            return bytes;
        } catch (IllegalArgumentException ex) {
            throw new VaultException("The daemon returned an invalid host vault share", ex);
        }
    }

    @Override
    public boolean forget() {
        refuseLinks();
        if (!Files.exists(socket, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new Unreachable(
                    socket, new IOException("There is no socket at the expected path"));
        }
        return call((daemon, limits) ->
                        daemon.forgetHostVaultShare(new ForgetHostVaultShareRequest(vault), limits))
                .wasHeld();
    }

    /**
     * One call of the vault's contract.
     *
     * @param <T> Its answer.
     */
    @FunctionalInterface
    private interface Call<T> {
        T ask(VaultClient daemon, Limits limits) throws CallFailedException;
    }

    private <T> T call(final Call<T> call) {
        return within(() -> exchange(call), timeout());
    }

    static <T> T within(java.util.function.Supplier<T> exchange, java.time.Duration timeout) {
        final var task = new java.util.concurrent.FutureTask<T>(exchange::get);
        Thread.ofPlatform().daemon(true).name("host-vault-call").start(task);
        try {
            return task.get(timeout.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.TimeoutException ex) {
            task.cancel(true);
            throw new VaultException(
                    "The host vault owner did not answer; retry after checking porelod", ex);
        } catch (InterruptedException ex) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new VaultException("Interrupted while waiting for the host vault owner", ex);
        } catch (java.util.concurrent.ExecutionException ex) {
            final Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException failure) {
                throw failure;
            }
            if (cause instanceof Error failure) {
                throw failure;
            }
            throw new VaultException("Cannot ask the host vault owner", ex);
        }
    }

    /** Refuses a link at the socket or at the directory holding it: neither is followed. */
    private void refuseLinks() {
        // The directory first: looking at the socket itself passes through it.
        final Path parent;
        try {
            // Its own name, so a trailing dot cannot have the check look through a link.
            parent = HttpServer.directoryOf(socket);
        } catch (IOException ex) {
            throw new VaultException(ex.getMessage() + ": " + socket);
        }
        if (Files.isSymbolicLink(parent)) {
            throw new VaultException(
                    "The daemon socket's directory must not be a symbolic link: " + parent);
        }
        if (Files.isSymbolicLink(socket)) {
            throw new VaultException("The daemon socket must not be a symbolic link: " + socket);
        }
    }

    private <T> T exchange(final Call<T> call) {
        refuseLinks();
        final java.time.Duration most = timeout();
        try (HttpClient http =
                SocketClients.of(new HttpClient.Settings(socket, most, this::requireOwnUid))) {
            return call.ask(new VaultClient(http), Limits.within(most));
        } catch (final NotAHostVault ex) {
            throw new org.fuin.porelo.vault.NotAHostVaultException();
        } catch (final OtherVaultKey ex) {
            throw new org.fuin.porelo.vault.OtherVaultKeyException("No keyslot takes that share");
        } catch (final Failed ex) {
            throw new VaultException(ex.message(), ex);
        } catch (final ContractException ex) {
            throw notAsked(ex);
        } catch (final CallFailedException ex) {
            throw switch (ex.why()) {
                case WRONG_OWNER ->
                        ex.getCause() instanceof final VaultException refused
                                ? refused
                                : notAsked(ex);
                case ANSWER_DEADLINE, WHOLE_DEADLINE ->
                        // A daemon that accepted and did not answer is there: never unreachable.
                        new VaultException(
                                "The host vault owner did not answer; retry after checking porelod",
                                ex);
                case NOT_CONNECTED, BROKEN_OFF -> new Unreachable(socket, ex);
                case UNREADABLE, TOO_LARGE, TOO_MANY_ANSWERS, CLOSED -> notAsked(ex);
            };
        }
    }

    /** Refuses a server of another account before a byte of the call is written. */
    private void requireOwnUid(final java.nio.channels.SocketChannel channel) {
        final boolean matches;
        try {
            matches = ownUid.test(channel);
        } catch (final RuntimeException ex) {
            throw new VaultException("Cannot establish the server uid at " + socket, ex);
        }
        if (!matches) {
            throw new VaultException(
                    "The server uid at "
                            + socket
                            + " differs from this account; refusing the host vault request");
        }
    }

    private VaultException notAsked(final Exception cause) {
        return new VaultException(
                "Cannot ask the host vault owner at " + socket + "; check porelod and retry",
                cause);
    }

    /** Public for {@code app.vault}, which uses it from its own package. */
    public static final class Unreachable extends VaultException {
        private static final long serialVersionUID = 1L;

        Unreachable(Path socket, Throwable cause) {
            super(
                    "There is no porelod reachable at "
                            + socket
                            + "; check the daemon and its socket path",
                    cause);
        }
    }
}
