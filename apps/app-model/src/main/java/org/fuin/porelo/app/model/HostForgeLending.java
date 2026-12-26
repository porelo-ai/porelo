package org.fuin.porelo.app.model;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * Lends a person's token for their host's own forge, asked of the host for each command, so that it
 * goes stale in no vault. Only for the port the host's root-owned file names, as anybody on a
 * shared machine may listen on another. Anything else, and a host that gives no token, is what
 * {@code otherwise} lends.
 */
public final class HostForgeLending implements GitCredentials {

    /**
     * The system's sudo, by its path: a bare name is looked up in the caller's own {@code PATH},
     * where a directory of the person's could hold another, not in the environment chosen below.
     */
    public static final Path SUDO = Path.of("/usr/bin/sudo");

    /**
     * All of the environment a call of the host program is given: the caller's own session (a
     * desktop's bus address, a terminal's variables) is no part of it, as the host program refuses
     * any variable it does not know.
     */
    public static final Map<String, String> HOST_ENVIRONMENT =
            Map.of("PATH", "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL", "C");

    private static final Pattern ONE_TOKEN = Pattern.compile("\\S+");

    private final PoreloContext context;

    private final GitCredentials otherwise;

    private final Path forgeConf;
    private final java.util.function.BooleanSupplier installed;

    private final org.fuin.porelo.core.feature.FeatureLocks features;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param otherwise What any other address is lent.
     * @param forgeConf Where the host names its forge's port: {@code forge.conf} under the
     *     context's host directory, which alone decides whether the host program is asked.
     */
    HostForgeLending(
            final PoreloContext context, final GitCredentials otherwise, final Path forgeConf) {
        this(
                context,
                otherwise,
                forgeConf,
                () -> java.nio.file.Files.isRegularFile(context.paths().hostProgram()));
    }

    /** Public for the tests that use it, which live in another package. */
    public HostForgeLending(
            final PoreloContext context,
            final GitCredentials otherwise,
            final Path forgeConf,
            final java.util.function.BooleanSupplier installed) {
        this(context, otherwise, forgeConf, installed, null);
    }

    HostForgeLending(
            final PoreloContext context,
            final GitCredentials otherwise,
            final Path forgeConf,
            final java.util.function.BooleanSupplier installed,
            final org.fuin.porelo.core.feature.@Nullable FeatureLocks features) {
        this.context = context;
        this.otherwise = otherwise;
        this.forgeConf = forgeConf;
        this.installed = installed;
        this.features =
                features == null ? org.fuin.porelo.core.feature.FeatureLocks.system() : features;
    }

    /** The host's forge is being taken out, or whether it is cannot be checked: nothing is lent. */
    public static final class ForgeRefused extends Exception {

        private static final long serialVersionUID = 1L;

        private final int code;

        ForgeRefused(final String message, final int code) {
            super(message);
            this.code = code;
        }

        /**
         * Returns the exit code: 75 while the forge is being taken out, 69 when that cannot be
         * checked, 77 when a review call would lend a token over plain http elsewhere.
         *
         * @return It.
         */
        public int code() {
            return code;
        }
    }

    /**
     * A git operation refused because the host's forge is being taken out (75) or that cannot be
     * checked (69): a command that ends on it exits with that code, not a gate failure's 70.
     */
    public static final class Withheld extends org.fuin.porelo.gate.GateException {

        private static final long serialVersionUID = 1L;

        private final int code;

        Withheld(final ForgeRefused refused) {
            super(String.valueOf(refused.getMessage()));
            this.code = refused.code();
        }

        @Override
        public int exitCode() {
            return code;
        }
    }

    /**
     * Holds the host's forge for one command, writing no record, as {@code doc/feature-locks.md}
     * allows a hold for one request: a removal of the forge is refused while the command has its
     * token, and a command is refused while the forge is being taken out. A forge whose lock file
     * is missing is held by nothing, and the command goes on as before.
     *
     * @param locks The machine's feature locks.
     * @return What lets the forge go when the command ends.
     * @throws ForgeRefused While the forge is being taken out, or when that cannot be checked.
     */
    public static AutoCloseable forgeHeld(final org.fuin.porelo.core.feature.FeatureLocks locks)
            throws ForgeRefused {
        final org.fuin.porelo.core.feature.FeatureLocks.RequestOutcome outcome;
        try {
            outcome = locks.forRequest(org.fuin.porelo.core.feature.Features.FORGE);
        } catch (final java.io.IOException ex) {
            throw new ForgeRefused(
                    "whether this host's forge is being taken out cannot be checked: "
                            + ex.getMessage(),
                    69);
        }
        return switch (outcome) {
            case org.fuin.porelo.core.feature.FeatureLocks.ForRequest held -> held.lock();
            case org.fuin.porelo.core.feature.FeatureLocks.NotInstalled _ -> () -> {};
            case org.fuin.porelo.core.feature.FeatureLocks.BeingTakenOut _ ->
                    throw new ForgeRefused(
                            "this host's forge is being taken out, so no token of it is lent;"
                                    + " try again once that removal has ended",
                            75);
        };
    }

    /**
     * Returns what holds the destination of each call of a forge reader, and of a review head's
     * fetch, on this machine. The public API and https hold nothing; plain http requires the
     * installed forge's lock and its root-owned port file.
     *
     * @param context The machine.
     * @return The lending check for every call that lends a token.
     */
    public static Lending forReview(final PoreloContext context) {
        return forReview(
                context.paths().hostDirectory().resolve("forge.conf"),
                org.fuin.porelo.core.feature.FeatureLocks.system(),
                path ->
                        java.nio.file.Files.readAttributes(
                                path, "unix:uid,mode", java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    /** The same check with the machine's files and file attributes supplied by a local test. */
    static Lending forReview(
            final Path forgeConf,
            final org.fuin.porelo.core.feature.FeatureLocks locks,
            final RootOwnedFile.Attributes attributes) {
        return address -> heldForReview(address, forgeConf, locks, attributes);
    }

    private static Lending.Held heldForReview(
            final String address,
            final Path forgeConf,
            final org.fuin.porelo.core.feature.FeatureLocks locks,
            final RootOwnedFile.Attributes attributes) {
        if (address.isEmpty()
                || ReviewAddress.origin(address) != null && !ReviewAddress.isLoopback(address)) {
            return () -> {};
        }
        if (!ReviewAddress.isLoopback(address)) throw addressRefused(address);
        final org.fuin.porelo.core.feature.FeatureLocks.RequestOutcome outcome;
        try {
            outcome = locks.forRequest(org.fuin.porelo.core.feature.Features.FORGE);
        } catch (java.io.IOException ex) {
            throw new LendingRefused(
                    "whether this host's forge is being taken out cannot be checked: "
                            + ex.getMessage(),
                    69);
        }
        final AutoCloseable held =
                switch (outcome) {
                    case org.fuin.porelo.core.feature.FeatureLocks.ForRequest request ->
                            request.lock();
                    case org.fuin.porelo.core.feature.FeatureLocks.NotInstalled _ ->
                            throw addressRefused(address);
                    case org.fuin.porelo.core.feature.FeatureLocks.BeingTakenOut _ ->
                            throw new LendingRefused(
                                    "this host's forge is being taken out, so no token of it is"
                                            + " lent; try again once that removal has ended",
                                    75);
                };
        try {
            // Hold first: removal cannot replace the port between this reading and the call.
            final HostForgeSettings settings = HostForgeSettings.read(forgeConf, attributes);
            if (settings == null
                    || !settings.validPort()
                    || !("http://127.0.0.1:" + settings.port())
                            .equals(ReviewAddress.origin(address))) {
                throw addressRefused(address);
            }
            return () -> letGo(held);
        } catch (RuntimeException | Error ex) {
            letGo(held);
            throw ex;
        }
    }

    private static LendingRefused addressRefused(final String address) {
        return new LendingRefused(
                "no token is lent to "
                        + withoutUserInformation(address)
                        + ": over plain http only this host's own forge, at the port its"
                        + " forge file names, is lent one",
                77);
    }

    /**
     * Returns an address as its words may show it: whatever stands before the last {@code @} of its
     * authority, a name and a password among it, is left out.
     */
    private static String withoutUserInformation(final String address) {
        final int colon = address.indexOf(':');
        if (colon < 0) {
            return address;
        }
        int start = colon + 1;
        while (start < address.length() && address.charAt(start) == '/') {
            start++;
        }
        int end = address.length();
        for (final char stop : new char[] {'/', '?', '#'}) {
            final int at = address.indexOf(stop, start);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        final int at = address.lastIndexOf('@', end - 1);
        return at < start ? address : address.substring(0, start) + address.substring(at + 1);
    }

    /**
     * Returns what lends a person's token for their host's own forge, the rest as {@code otherwise}
     * does, the forge's port named by the context's host directory.
     *
     * @param context The machine.
     * @param otherwise What any other address is lent.
     * @return The credentials.
     */
    public static HostForgeLending around(
            final PoreloContext context, final GitCredentials otherwise) {
        return new HostForgeLending(
                context, otherwise, context.paths().hostDirectory().resolve("forge.conf"));
    }

    /** Lets a held forge go; closing the descriptor lets the lock go whatever it says. */
    static void letGo(final AutoCloseable held) {
        try {
            held.close();
        } catch (final Exception ex) {
            // The descriptor is closed: the kernel let the lock go.
        }
    }

    @Override
    public Lease forPush(String url) {
        return onTheForge(url) ? forUrl(url) : otherwise.forPush(url);
    }

    @Override
    public Lease forUrl(final String url) {
        // Read once: the address checked is the one the header is named for.
        final String port = HostForgeAddress.port(forgeConf);
        if (port == null || !onTheForgeAt(url, port)) {
            return otherwise.forUrl(url);
        }
        // Asked before the forge is held: an adapter that cannot say it leaves no lock behind.
        final String user;
        try {
            user = HostForgeSettings.tokenUser(context, forgeConf);
        } catch (final CredentialRefusal ex) {
            throw new org.fuin.porelo.gate.GateException(String.valueOf(ex.getMessage()));
        }
        final AutoCloseable held;
        try {
            held = forgeHeld(features);
        } catch (final ForgeRefused ex) {
            throw new Withheld(ex);
        }
        try {
            final String token = token();
            if (token == null) {
                letGo(held);
                return otherwise.forUrl(url);
            }
            return lease(held, port, new ForgeToken(user, token));
        } catch (final RuntimeException | Error ex) {
            // Every way out but the lease lets the forge go: the lease does so when it closes.
            letGo(held);
            throw ex;
        }
    }

    /** The lease of a token for this forge, which lets the forge go when it closes. */
    private static Lease lease(
            final AutoCloseable held, final String port, final ForgeToken token) {
        // Named for this forge alone: git's own settings can rewrite an address after it was
        // checked here, and the header must not follow it.
        final String headerKey = "http.http://127.0.0.1:" + port + "/.extraHeader";
        final String header = token.header();
        return new Lease() {
            @Override
            public Map<String, String> environment() {
                return Map.of(
                        "GIT_CONFIG_COUNT", "2",
                        "GIT_CONFIG_KEY_0", headerKey,
                        "GIT_CONFIG_VALUE_0", header,
                        "GIT_CONFIG_KEY_1", "http.followRedirects",
                        "GIT_CONFIG_VALUE_1", "false",
                        "GIT_ALLOW_PROTOCOL", "http");
            }

            @Override
            public List<String> arguments() {
                return List.of();
            }

            @Override
            public void close() {
                letGo(held);
            }
        };
    }

    private boolean onTheForge(final String url) {
        return onTheForge(url, forgeConf);
    }

    static boolean onTheForge(final String url, final Path forgeConf) {
        final String port = HostForgeAddress.port(forgeConf);
        return port != null && onTheForgeAt(url, port);
    }

    private static boolean onTheForgeAt(final String url, final String port) {
        return Pattern.matches("http://127\\.0\\.0\\.1:" + port + "/[^\\s@?#]*", url.strip());
    }

    /**
     * A call of the host program through the system's sudo, in the root directory and its chosen
     * environment.
     *
     * @param program The host program.
     * @param arguments Its arguments.
     * @return The command.
     */
    public static Command onHost(final Path program, final String... arguments) {
        final String[] line = new String[arguments.length + 3];
        line[0] = SUDO.toString();
        line[1] = "-n";
        line[2] = program.toString();
        System.arraycopy(arguments, 0, line, 3, arguments.length);
        return Command.of(line).in(Path.of("/")).withChosenEnvironment(HOST_ENVIRONMENT);
    }

    private @Nullable String token() {
        if (!installed.getAsBoolean()) {
            throw new org.fuin.porelo.gate.GateException(
                    "the host's /usr/sbin/porelo-host is missing; install the porelo-host package");
        }
        final CommandResult asked;
        try {
            asked =
                    context.runner()
                            .run(
                                    // A token of its own for this command: a plain forge-token
                                    // replaces every token of the login, a running task's too.
                                    onHost(context.paths().hostProgram(), "forge", "lend-token")
                                            .withInput(""));
        } catch (final CommandException ex) {
            CalledOff.passOn(ex);
            return null;
        }
        final String out = asked.standardOutput();
        // One line end a helper may print after the token is no part of it.
        final String token = out.endsWith("\n") ? out.substring(0, out.length() - 1) : out;
        return asked.successful() && ONE_TOKEN.matcher(token).matches() ? token : null;
    }
}
