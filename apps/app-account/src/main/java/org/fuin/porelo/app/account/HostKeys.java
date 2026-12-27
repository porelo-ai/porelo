package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.WindowsSsh;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.OwnerOnlyFolder;
import org.jspecify.annotations.Nullable;

/**
 * The host keys this machine trusts, and the ones a host offers.
 *
 * <p><strong>An unknown host key is a question, not a decision.</strong> Accepting on first use is
 * what everybody does and it is what an interception looks like; refusing silently leaves a daemon
 * stuck with no way to say why. So a host nobody has vouched for stops the work, and what stopped
 * it is answered with every key that host offered - type and fingerprint, as this machine saw them
 * - so a person can compare them with what they were told and say which one is real.
 *
 * <p><strong>Neither is accept-new, anywhere.</strong> Not on a fetch somebody started, and not on
 * the timer either: a machine that quietly learns a host at three in the morning has decided the
 * question that this refuses to decide. The first follow is where a person is present, and that is
 * where it is settled. The operator's ruling, 2026-09-19.
 */
public final class HostKeys {

    private HostKeys() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * One key a host offers.
     *
     * @param type The algorithm, as ssh names it.
     * @param fingerprint {@code SHA256:...}, the form ssh itself prints and a person is told.
     * @param line The {@code known_hosts} line it would be recorded as. Not shown to anybody; it is
     *     what {@link #trust} writes once somebody has confirmed the fingerprint.
     */
    public record Offered(String type, String fingerprint, String line) {

        /**
         * Returns this as plain values, without the line.
         *
         * @return type and fingerprint.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", type);
            map.put("fingerprint", fingerprint);
            return map;
        }
    }

    /**
     * A host as ssh reaches it: a name or an address, and the port.
     *
     * <p><strong>The port is part of whom this machine has met.</strong> ssh remembers a host on
     * port 22 by its bare name and on any other port as {@code [host]:port}, so a key confirmed for
     * one says nothing about the other - and asking port 22 about a forge on 7999 asks a different
     * service, or nobody.
     *
     * @param host The name or address, without brackets.
     * @param port The port.
     */
    public record Address(String host, int port) {

        /** The port ssh uses when an address names none. */
        public static final int SSH = 22;

        /**
         * Reads a host as a person types it and every hint prints it: {@code forge.example.org},
         * {@code forge.example.org:7999} or {@code [2001:db8::1]:7999}.
         *
         * <p>A port of 22 written out is the same as none. An address with more than one colon and
         * no brackets is an IPv6 address on port 22, never split at its colons.
         *
         * @param name What was typed.
         * @return The address.
         * @throws IllegalArgumentException For no host, a host that would be read as an option, or
         *     a port that is no port.
         */
        public static Address of(final String name) {
            final String said = name.strip();
            final String host;
            final @Nullable String port;
            if (said.startsWith("[")) {
                final int close = said.indexOf(']');
                if (close < 0 || close < said.length() - 1 && said.charAt(close + 1) != ':') {
                    throw new IllegalArgumentException(
                            "'" + said + "' is not a host - write it as [address]:port");
                }
                host = said.substring(1, close);
                port = close < said.length() - 1 ? said.substring(close + 2) : null;
            } else if (said.indexOf(':') >= 0 && said.indexOf(':') == said.lastIndexOf(':')) {
                host = said.substring(0, said.indexOf(':'));
                port = said.substring(said.indexOf(':') + 1);
            } else {
                host = said;
                port = null;
            }
            // Handed to a program as an argument: a leading dash would be read as an option.
            if (host.isEmpty()
                    || host.startsWith("-")
                    || host.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("'" + said + "' is not a host");
            }
            return new Address(host, port == null ? SSH : portOf(said, port));
        }

        private static int portOf(final String said, final String port) {
            if (!port.matches("[0-9]{1,5}")
                    || Integer.parseInt(port) < 1
                    || Integer.parseInt(port) > 65535) {
                throw new IllegalArgumentException(
                        "'" + said + "' names no port - write it as host:port");
            }
            return Integer.parseInt(port);
        }

        /**
         * Returns the host an address reaches, when git reaches it over ssh.
         *
         * <p>{@code ssh://[user@]host[:port]/path} with its port, and {@code [user@]host:path},
         * which is always port 22.
         *
         * @param upstream The address.
         * @return The host, or {@code null} for an address git does not reach over ssh.
         */
        public static @Nullable Address ofUpstream(final @Nullable String upstream) {
            if (upstream == null) {
                return null;
            }
            final String said = upstream.strip();
            try {
                if (said.startsWith("ssh://")) {
                    final String rest = said.substring("ssh://".length());
                    final String authority =
                            rest.indexOf('/') < 0 ? rest : rest.substring(0, rest.indexOf('/'));
                    return of(authority.substring(authority.lastIndexOf('@') + 1));
                }
                // 'user@host:path' and 'host:path' alike: git reads both as ssh.
                final java.util.regex.Matcher scp =
                        java.util.regex.Pattern.compile("(?:[^/@:]+@)?([^/:@]+):.*").matcher(said);
                return !said.contains("://") && scp.matches()
                        ? new Address(of(scp.group(1)).host(), SSH)
                        : null;
            } catch (final IllegalArgumentException ex) {
                return null;
            }
        }

        /**
         * Returns the host as a person types it: the bare name on port 22, {@code host:port} on
         * another.
         *
         * @return The name {@link #of} reads back.
         */
        public String name() {
            if (port == SSH) {
                return host;
            }
            return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
        }

        /**
         * Returns the name ssh looks the host up by in {@code known_hosts}.
         *
         * @return The bare host on port 22, {@code [host]:port} on another.
         */
        public String entry() {
            return port == SSH ? host : "[" + host + "]:" + port;
        }
    }

    /** What git says when it has not met the host. */
    private static final String UNKNOWN = "Host key verification failed";

    /** What ssh says when it has met the host and the key is not the one it remembers. */
    private static final String CHANGED = "REMOTE HOST IDENTIFICATION HAS CHANGED";

    /**
     * Returns the host of an address as {@code trust-host} takes it, so a hint can be typed back as
     * it is printed.
     *
     * @param url The address.
     * @return {@code host:port} off port 22, the bare host on it, and for an address not reached
     *     over ssh its host as the credentials name it.
     */
    public static String nameOf(final @Nullable String url) {
        final Address address = Address.ofUpstream(url);
        return address != null ? address.name() : String.valueOf(GitCredentialNames.hostOf(url));
    }

    /**
     * Tells whether git failed over the host's key rather than over a credential.
     *
     * @param said What git wrote.
     * @return {@code true} when this is about the host key.
     */
    public static boolean refusedTheHost(final String said) {
        return said.contains(UNKNOWN) || said.contains(CHANGED) || said.contains("ssh-askpass");
    }

    /**
     * Tells whether the host's key is not the one this machine remembers.
     *
     * @param said What git wrote.
     * @return {@code true} for a key that changed, which is the one to be afraid of.
     */
    public static boolean changed(final String said) {
        return said.contains(CHANGED);
    }

    /**
     * What asking a host for its keys brought.
     *
     * @param offered The keys, empty when none was read.
     * @param unread Why none was read, in the words of the program that asked, or {@code null} when
     *     one was.
     */
    public record Scan(List<Offered> offered, @Nullable String unread) {}

    /**
     * What came of a key a person confirmed.
     *
     * @param recorded What was recorded, or {@code null} when the host offers no such key now.
     * @param unread Why no key of the host was read at all, or {@code null} when one was.
     */
    public record Confirmed(@Nullable Offered recorded, @Nullable String unread) {}

    /** The kinds of key asked for, each as {@code HostKeyAlgorithms} names it. */
    private static final Map<String, String> KINDS = kinds();

    private static Map<String, String> kinds() {
        final Map<String, String> kinds = new LinkedHashMap<>();
        kinds.put("ed25519", "ssh-ed25519");
        kinds.put("ecdsa", "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521");
        kinds.put("rsa", "rsa-sha2-512,rsa-sha2-256,ssh-rsa");
        return java.util.Collections.unmodifiableMap(kinds);
    }

    /** How long ssh may take for one kind of key, the connection and all that follows. */
    private static final java.time.Duration ONE_KIND = java.time.Duration.ofSeconds(15);

    /** What Windows' ssh puts before the reason why it reached no host, naming none. */
    private static final String NEVER_CONNECTED =
            "banner exchange: Connection to UNKNOWN port -1: ";

    /** How many different lines of a program's words a reason holds. */
    private static final int MOST_LINES = 3;

    /**
     * Returns the keys a host offers right now.
     *
     * @param machine Runs the program that asks, and names the limits it runs under.
     * @param host The host as {@link Address#of} reads it, on its port.
     * @return What it offered, empty when none was read.
     * @throws IllegalArgumentException For a host that is no host.
     */
    public static List<Offered> offeredBy(final AccountContext machine, final String host) {
        return scan(machine, host).offered();
    }

    /**
     * Asks a host for the keys it offers right now: with {@code ssh-keyscan}, and on Windows, whose
     * own cannot agree on a key exchange with a current server, with {@code ssh}.
     *
     * @param machine Runs the program that asks, and names the limits it runs under.
     * @param host The host as {@link Address#of} reads it, on its port.
     * @return What it offered, or why none was read.
     * @throws IllegalArgumentException For a host that is no host.
     */
    public static Scan scan(final AccountContext machine, final String host) {
        return scan(machine.runner(), machine::limits, host, HostSystem.current());
    }

    /** Takes the system, for a test. */
    static Scan scan(
            final CommandRunner runner,
            final java.util.function.Supplier<LimitFactors> limits,
            final String host,
            final HostSystem system) {
        final Address address = Address.of(host);
        if (system != HostSystem.WINDOWS) {
            return scannedByKeyscan(runner, address);
        }
        try {
            return scannedBySsh(runner, limits.get().services(ONE_KIND), address);
        } catch (final IOException ex) {
            return new Scan(List.of(), "the folder of the scan failed: " + ex.getMessage());
        }
    }

    private static Scan scannedByKeyscan(final CommandRunner runner, final Address address) {
        final List<String> scan = new ArrayList<>(List.of("ssh-keyscan", "-T", "10"));
        if (address.port() != Address.SSH) {
            scan.addAll(List.of("-p", String.valueOf(address.port())));
        }
        scan.add(address.host());
        final CommandResult scanned = runner.run(Command.of(scan));
        return scan(
                offered(address, scanned.standardOutput()), "ssh-keyscan", scanned.standardError());
    }

    /** Lets ssh write each kind of key into a file of its own; its exit code says nothing. */
    private static Scan scannedBySsh(
            final CommandRunner runner, final java.time.Duration limit, final Address address)
            throws IOException {
        final List<Offered> offered = new ArrayList<>();
        final StringBuilder said = new StringBuilder();
        boolean ended = false;
        try (ScanFolder folder = new ScanFolder(OwnerOnlyFolder.create("porelo-host-keys-"))) {
            for (final Map.Entry<String, String> kind : KINDS.entrySet()) {
                final Path file = folder.path().resolve(kind.getKey());
                final Command asking =
                        Command.of(asking(address, kind.getValue(), file))
                                .withChosenEnvironment(environment(System::getenv))
                                .withTimeout(limit);
                String words;
                try {
                    words = runner.run(asking).standardError();
                    ended = false;
                } catch (final CommandException ex) {
                    if (!ex.timedOut()) {
                        throw ex;
                    }
                    words = ex.standardError();
                    ended = true;
                }
                final List<Offered> read =
                        Files.isRegularFile(file)
                                ? offered(address, Files.readString(file, StandardCharsets.UTF_8))
                                : List.of();
                offered.addAll(read);
                said.append(words).append('\n');
                if (unreachable(words) || ended && read.isEmpty()) {
                    break;
                }
            }
        }
        final Scan scan = scan(offered, "ssh", said.toString());
        return scan.unread() == null || !ended
                ? scan
                : new Scan(
                        List.of(),
                        scan.unread() + " (ended after " + limit.toSeconds() + " seconds)");
    }

    /**
     * ssh as nobody, with no way to log in, no file and no agent of the person's; a server that
     * lets nobody in all the same is asked for no session, and ssh stays until its limit.
     */
    private static List<String> asking(
            final Address address, final String algorithms, final Path file) {
        return List.of(
                WindowsSsh.program("ssh"),
                "-F",
                "none",
                "-T",
                "-N",
                "-o",
                "BatchMode=yes",
                "-o",
                "ConnectTimeout=10",
                "-o",
                "StrictHostKeyChecking=accept-new",
                "-o",
                knownHosts(file),
                "-o",
                "GlobalKnownHostsFile=none",
                "-o",
                "HashKnownHosts=no",
                "-o",
                "UpdateHostKeys=no",
                "-o",
                "HostKeyAlgorithms=" + algorithms,
                "-o",
                "IdentityAgent=none",
                "-o",
                "IdentityFile=none",
                "-o",
                "IdentitiesOnly=yes",
                "-o",
                "PreferredAuthentications=none",
                "-o",
                "PubkeyAuthentication=no",
                "-o",
                "PasswordAuthentication=no",
                "-o",
                "KbdInteractiveAuthentication=no",
                "-o",
                "GSSAPIAuthentication=no",
                "-o",
                "ForwardAgent=no",
                "-o",
                "ClearAllForwardings=yes",
                "-o",
                "ProxyCommand=none",
                "-o",
                "ProxyJump=none",
                "-l",
                "nobody",
                "-p",
                String.valueOf(address.port()),
                "--",
                address.host());
    }

    /** The option that names a file, in which ssh reads a percent sign as the start of a token. */
    static String knownHosts(final Path file) {
        return "UserKnownHostsFile=\"" + PinnedHostSsh.path(file).replace("%", "%%") + "\"";
    }

    /** What ssh is given of the caller's environment: never the person's agent. */
    static Map<String, String> environment(final java.util.function.UnaryOperator<String> source) {
        return PinnedHostSsh.environment(
                name -> "SSH_AUTH_SOCK".equals(name) ? "" : source.apply(name));
    }

    /** Whether ssh never reached the host, so that no other kind of key would do either. */
    private static boolean unreachable(final String said) {
        return said.contains("connect to host ")
                || said.contains("Could not resolve hostname ")
                || said.contains(NEVER_CONNECTED);
    }

    private static Scan scan(final List<Offered> offered, final String program, final String said) {
        if (!offered.isEmpty()) {
            return new Scan(List.copyOf(offered), null);
        }
        // ssh-keyscan names the server it reached in a comment.
        final String reason =
                said.lines()
                        .map(line -> line.strip().replace(NEVER_CONNECTED, ""))
                        .map(RegistryText::printable)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .distinct()
                        .limit(MOST_LINES)
                        .collect(java.util.stream.Collectors.joining("; "));
        return new Scan(
                List.of(),
                reason.isEmpty() ? program + " named no reason" : program + " said: " + reason);
    }

    /** Reads the keys from lines as {@code known_hosts} has them. */
    private static List<Offered> offered(final Address address, final String lines) {
        final List<Offered> offered = new ArrayList<>();
        for (final String line : lines.split("\n")) {
            final String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            final String[] fields = stripped.split("\\s+");
            if (fields.length < 3) {
                continue;
            }
            final String fingerprint = fingerprintOf(fields[2]);
            if (!fingerprint.isEmpty()) {
                // Under the name ssh will look up, whatever the scan printed: what is written is
                // what a fetch asks for.
                offered.add(
                        new Offered(
                                fields[1],
                                fingerprint,
                                address.entry() + " " + fields[1] + " " + fields[2]));
            }
        }
        return offered;
    }

    /** The folder of one scan, gone with all it holds however the scan ends. */
    private record ScanFolder(Path path) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            final List<Path> held;
            try (java.util.stream.Stream<Path> files = Files.list(path)) {
                held = files.toList();
            }
            for (final Path file : held) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(path);
        }
    }

    /**
     * Records one key for a host, and only if the host still offers exactly that one.
     *
     * <p><strong>The fingerprint comes from the person.</strong> They were shown what the host
     * offered, they compared it with what they were told out of band, and they say which. Asking
     * the host again here is not a second opinion - it is what stops a key that arrived between
     * being shown and being confirmed from being the one that is written.
     *
     * @param machine Runs the program that asks, and names the limits it runs under.
     * @param xdg The account's directories.
     * @param host The host as {@link Address#of} reads it, on its port.
     * @param fingerprint What the person confirmed, {@code SHA256:...}.
     * @return What was recorded, or why nothing was.
     * @throws IOException If the file cannot be written.
     */
    public static Confirmed trust(
            final AccountContext machine,
            final XdgPaths xdg,
            final String host,
            final String fingerprint)
            throws IOException {
        final String wanted = fingerprint.strip();
        final Scan scan = scan(machine, host);
        for (final Offered candidate : scan.offered()) {
            if (candidate.fingerprint().equals(wanted)) {
                final Path file = knownHostsFile(xdg);
                Directories.create(file.getParent());
                final String existing =
                        Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
                if (!existing.contains(candidate.line())) {
                    Files.writeString(
                            file,
                            existing
                                    + (existing.isEmpty() || existing.endsWith("\n") ? "" : "\n")
                                    + candidate.line()
                                    + "\n",
                            StandardCharsets.UTF_8);
                }
                return new Confirmed(candidate, null);
            }
        }
        return new Confirmed(null, scan.unread());
    }

    /**
     * Tells whether this machine already remembers a key for a host.
     *
     * @param xdg The account's directories.
     * @param host The host as {@link Address#of} reads it, on its port: a key for port 22 says
     *     nothing about another.
     * @return {@code true} when something is recorded for it.
     */
    public static boolean known(final XdgPaths xdg, final String host) {
        // In small letters too: ssh records a host so and looks for it so, however it was written.
        final String given = Address.of(host).entry();
        final java.util.Set<String> entries =
                java.util.Set.copyOf(List.of(given, given.toLowerCase(java.util.Locale.ROOT)));
        final Path file = knownHostsFile(xdg);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                    // By the names in the first field, exactly: as a prefix,
                    // '[forge.example.org.evil]:22' counted for forge.example.org.
                    .anyMatch(
                            line ->
                                    java.util.Arrays.asList(
                                                    line.strip().split("\\s+")[0].split(","))
                                            .stream()
                                            .anyMatch(entries::contains));
        } catch (final IOException ex) {
            return false;
        }
    }

    /**
     * Returns where host keys are remembered, making the directory if it is not there.
     *
     * @param xdg The account's directories.
     * @return The file.
     */
    public static Path knownHostsFile(final XdgPaths xdg) {
        // state() is ALREADY '<XDG_STATE_HOME>/porelo', so resolving 'porelo' onto it wrote
        // '.../state/porelo/porelo/known_hosts' - a directory nothing creates, so ssh warned
        // "Failed to add the host to the list of known hosts" on every single fetch and learned
        // nothing from one fetch to the next. Found by an interface that read the warning instead
        // of skipping past it.
        final Path file = xdg.state().resolve("known_hosts");
        try {
            Directories.create(file.getParent());
        } catch (final IOException ex) {
            // ssh will say it could not write; that is its message to give, not ours to guess at.
            return file;
        }
        return file;
    }

    /**
     * Returns what git should run instead of plain ssh.
     *
     * <p><strong>This belongs to the destination, not to the credential.</strong> It used to be
     * built only where a key was lent, so a machine with nothing to lend ran git with no policy at
     * all - and ssh went looking for {@code ssh-askpass} in a daemon, failed on the host key, and
     * the answer blamed the vault. An ssh destination needs the policy whether or not anything can
     * be lent to it.
     *
     * <p><strong>Strict, never accept-new.</strong> A host nobody has vouched for stops the work
     * and is answered as a question - see {@link #offeredBy}.
     *
     * @param xdg The account's directories.
     * @param identityFile A key file to name, or {@code null}.
     * @return The command for {@code GIT_SSH_COMMAND}.
     */
    public static String sshCommand(final XdgPaths xdg, final @Nullable String identityFile) {
        // Shell quoting and SSH's own path quoting are separate: both must keep the pin whole.
        final String policy =
                PinnedHostSsh.options(knownHostsFile(xdg)).stream()
                        .map(
                                option ->
                                        option.startsWith("UserKnownHostsFile=")
                                                ? word(option)
                                                : option)
                        .collect(java.util.stream.Collectors.joining(" "));
        return PinnedHostSsh.program()
                + " "
                + policy
                + (identityFile == null
                        ? ""
                        : " -i " + word(identityFile) + " -o IdentitiesOnly=yes");
    }

    /** One shell word, whatever it holds. */
    private static String word(final String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * Returns a key's fingerprint as ssh prints it.
     *
     * @param base64 The key.
     * @return {@code SHA256:...}, or empty when it is no base64.
     */
    public static String fingerprintOf(final String base64) {
        try {
            return "SHA256:"
                    + Base64.getEncoder()
                            .withoutPadding()
                            .encodeToString(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(Base64.getDecoder().decode(base64)));
        } catch (final java.security.NoSuchAlgorithmException | IllegalArgumentException ex) {
            return "";
        }
    }
}
