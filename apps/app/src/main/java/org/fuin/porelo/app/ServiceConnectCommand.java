package org.fuin.porelo.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Joins this process's standard input and output to a service the host serves on a Unix socket,
 * named by its entry in the host's service list.
 *
 * <p>Run on a host over ssh, once per connection, so a window on another machine carries one
 * service through one ssh channel with no port of its own. It connects as the person, so the gate
 * behind the socket takes the login from the peer's credentials as it does for a local client: it
 * carries no credential, reads no card and resolves no name. Since those credentials are the
 * person's sign-in, a socket is connected to only where root alone could have placed it.
 */
@Command(
        name = "connect",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = {
            "Joins standard input and output to a service of this host, for ssh.",
            "Names are the entries of the host's service list, which its root-owned host.json"
                    + " gives with the socket each is served on, then the sockets the installed"
                    + " transports report: a role one transport reports, or a transport's name for"
                    + " its only socket.",
            "Exit 64 for an unknown name; 69 when the host serves none, its socket refuses, the"
                    + " socket is not in root's directories alone, the host's list is unreadable,"
                    + " a role is reported by more than one transport, a transport reports no"
                    + " socket or several under its name, or its describe is refused."
        })
public class ServiceConnectCommand
        implements Callable<Integer>, org.fuin.porelo.app.base.PoreloFactory.ContextAware {

    /** The file porelo-host writes its service list to: root's, never read from another's. */
    static final Path HOST_FILE = Path.of("/etc/porelo-host/host.json");

    /** The most bytes of the host's file read. */
    private static final int MOST_BYTES = 1024 * 1024;

    /** The most entries a host's service list holds. */
    private static final int MOST_ENTRIES = 64;

    /** Enough for a whole answer in one read, and small enough not to matter if it is not. */
    private static final int BUFFER = 64 * 1024;

    @Parameters(
            index = "0",
            paramLabel = "NAME",
            description = "An entry name of the host's service list.")
    private String role = "";

    @Spec private CommandSpec spec;

    private final Sockets sockets;

    private Transports transports;

    private org.fuin.porelo.app.base.PoreloContext context =
            org.fuin.porelo.app.base.PoreloContext.UNSET;

    private final RootOwnedFile.Attributes attributes;

    private final Root root;

    private final InputStream in;

    private final OutputStream out;

    /** For the command line: the host's own sockets, standard input and output. */
    public ServiceConnectCommand() {
        this(
                ServiceConnectCommand::hostSockets,
                () -> {
                    throw new IllegalStateException("The transports are set below");
                },
                path -> Files.readAttributes(path, "unix:uid,mode", LinkOption.NOFOLLOW_LINKS),
                ServiceConnectCommand::rootAsSeenHere,
                System.in,
                System.out);
        // The factors are those of the context the command is given, as other commands' are.
        this.transports = installedTransports(() -> context.limits());
    }

    @Override
    public void setContext(final org.fuin.porelo.app.base.PoreloContext context) {
        this.context = context;
    }

    /**
     * Constructor.
     *
     * @param sockets Reads each entry's socket from the host's file.
     * @param transports Reads the sockets each installed transport's describe reports.
     * @param attributes Reads a path's owner and mode without following a link.
     * @param root Root's uid as this process sees it.
     * @param in What goes to the service.
     * @param out Where the service's bytes go, and nothing else.
     */
    ServiceConnectCommand(
            final Sockets sockets,
            final Transports transports,
            final RootOwnedFile.Attributes attributes,
            final Root root,
            final InputStream in,
            final OutputStream out) {
        this.sockets = sockets;
        this.transports = transports;
        this.attributes = attributes;
        this.root = root;
        this.in = in;
        this.out = out;
    }

    /** Reads the socket each entry of the host's service list is served on. */
    @FunctionalInterface
    interface Sockets {
        /**
         * Returns the sockets.
         *
         * @return Each entry's name to its socket, or {@code null} for an entry with none.
         * @throws NoSuchFileException When the host writes no such file.
         * @throws IOException When the file is not root's or does not hold a service list.
         */
        Map<String, @Nullable Path> read() throws IOException;
    }

    /** The installed transports and what each one's describe reports; the host's file has none. */
    @FunctionalInterface
    interface Transports {
        /**
         * Describes every usable transport installed, once each.
         *
         * @return Each one's name to what it reported.
         * @throws IOException When the catalog cannot be listed.
         */
        Map<String, Reported> read() throws IOException;
    }

    /**
     * What one transport's describe reported.
     *
     * @param sockets Its sockets by role, in the order reported.
     * @param failure Why it could not be asked or its describe is refused, as one printable line,
     *     or {@code null}.
     */
    record Reported(Map<String, Path> sockets, @Nullable String failure) {}

    /** Root's uid as this process sees it. */
    @FunctionalInterface
    interface Root {
        /**
         * Returns root's uid.
         *
         * @return It.
         * @throws IOException When root's files cannot be told from another's here.
         */
        int uid() throws IOException;
    }

    @Override
    public Integer call() {
        final PrintWriter err = spec.commandLine().getErr();
        // What is printed of the name: the person typed it, so it is cleaned once, here.
        final String shown = AdapterWords.shown(role);
        Map<String, @Nullable Path> known = Map.of();
        String hostFailure = null;
        try {
            known = sockets.read();
        } catch (final NoSuchFileException ex) {
            hostFailure = shown + ": this host serves none: no service list";
        } catch (final IOException | java.io.UncheckedIOException ex) {
            hostFailure = shown + ": " + AdapterWords.shown(String.valueOf(ex.getMessage()));
        }
        Path socket = known.get(role);
        final java.util.Set<String> names = new java.util.LinkedHashSet<>(known.keySet());
        if (known.containsKey(role) && socket == null) {
            return refuse(
                    err, 69, shown + ": this host serves none: its service list gives no socket");
        }
        if (socket == null) {
            final Map<String, Reported> installed;
            try {
                installed = transports.read();
            } catch (final IOException | RuntimeException ex) {
                return refuse(
                        err,
                        69,
                        shown
                                + ": the installed transports: "
                                + AdapterWords.shown(String.valueOf(ex.getMessage())));
            }
            names.addAll(installed.keySet());
            final java.util.List<String> reporting = new java.util.ArrayList<>();
            final java.util.List<String> failed = new java.util.ArrayList<>();
            installed.forEach(
                    (name, each) -> {
                        if (each.failure() != null) {
                            failed.add(AdapterWords.shown(name + " (" + each.failure() + ")"));
                        } else if (each.sockets().containsKey(role)) {
                            reporting.add(name);
                        }
                    });
            if (reporting.size() > 1) {
                return refuse(
                        err,
                        69,
                        shown
                                + ": the role is reported by more than one transport: "
                                + AdapterWords.shown(String.join(", ", reporting)));
            }
            if (reporting.size() == 1) {
                final Reported only = installed.get(reporting.getFirst());
                socket = only == null ? null : only.sockets().get(role);
                if (!failed.isEmpty()) {
                    err.println(
                            "porelo: "
                                    + shown
                                    + ": could not be asked, and may report it too: "
                                    + String.join("; ", failed));
                    err.flush();
                }
            } else if (installed.containsKey(role)) {
                final Reported named = installed.get(role);
                if (named.failure() != null) {
                    return refuse(err, 69, shown + ": " + named.failure());
                }
                if (named.sockets().size() == 1) {
                    socket = named.sockets().values().iterator().next();
                } else {
                    return refuse(
                            err,
                            69,
                            shown
                                    + (named.sockets().isEmpty()
                                            ? ": its describe reports no socket"
                                            : ": its describe reports several sockets; name one of"
                                                    + " the roles: "
                                                    + AdapterWords.shown(
                                                            String.join(
                                                                    ", ",
                                                                    named.sockets().keySet()))));
                }
            }
            if (socket == null && !failed.isEmpty()) {
                return refuse(
                        err,
                        69,
                        shown
                                + ": no installed transport reports it; could not be asked: "
                                + String.join("; ", failed)
                                + (hostFailure == null ? "" : "; " + hostFailure));
            }
        }
        if (socket == null) {
            if (hostFailure != null) {
                return refuse(err, 69, hostFailure);
            }
            return refuse(
                    err,
                    64,
                    "no service '"
                            + shown
                            + "'; the host serves "
                            + (names.isEmpty()
                                    ? "none"
                                    : AdapterWords.shown(String.join(", ", names))));
        }
        try {
            check(socket, root.uid());
        } catch (final NoSuchFileException ex) {
            return refuse(err, 69, shown + ": this host serves none: no socket at " + socket);
        } catch (final IOException ex) {
            return refuse(err, 69, shown + ": " + ex.getMessage());
        }
        final SocketChannel channel;
        try {
            channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        } catch (final IOException ex) {
            return refuse(err, 70, shown + ": " + ex.getMessage());
        }
        try (channel) {
            try {
                channel.connect(UnixDomainSocketAddress.of(socket));
            } catch (final ConnectException ex) {
                return refuse(
                        err, 69, shown + ": the socket at " + socket + " refuses connections");
            } catch (final IOException ex) {
                return refuse(
                        err,
                        69,
                        shown + ": the socket at " + socket + " refuses: " + ex.getMessage());
            }
            carry(channel, in, out);
            return 0;
        } catch (final IOException ex) {
            return refuse(err, 70, shown + ": " + ex.getMessage());
        }
    }

    /**
     * Refuses a socket a stranger could have placed: every directory above it root's and written by
     * root alone, and the socket a socket nobody else may write. Its owner is the service's own
     * account, so only the directory says root put it there.
     */
    private void check(final Path socket, final int rootUid) throws IOException {
        final Map<String, Object> own = attributes.read(socket);
        final int mode = mode(socket, own);
        if ((mode & 0170000) != 0140000) {
            throw new IOException("refusing " + socket + ": not a socket");
        }
        if ((mode & 0002) != 0) {
            throw new IOException("refusing " + socket + ": writable by others");
        }
        for (Path parent = socket.getParent(); parent != null; parent = parent.getParent()) {
            final Map<String, Object> values = attributes.read(parent);
            final int directory = mode(parent, values);
            if ((directory & 0170000) != 0040000) {
                throw new IOException("refusing " + parent + ": not a directory");
            }
            if (!Integer.valueOf(rootUid).equals(values.get("uid"))) {
                throw new IOException("refusing " + parent + ": not owned by root");
            }
            if ((directory & 0022) != 0) {
                throw new IOException("refusing " + parent + ": writable by group or others");
            }
        }
    }

    private static int mode(final Path path, final Map<String, Object> values) throws IOException {
        if (!(values.get("mode") instanceof Number mode)) {
            throw new IOException("refusing " + path + ": its mode cannot be read");
        }
        return mode.intValue();
    }

    /**
     * Copies bytes both ways: the input's end half-closes the socket, so a service waiting for the
     * rest of a request sees its end, and the service's end ends the command. A failure on either
     * way ends it too, as a failure: a request cut short is not a request ended.
     */
    private static void carry(
            final SocketChannel channel, final InputStream in, final OutputStream out)
            throws IOException {
        final OutputStream toService = Channels.newOutputStream(channel);
        final AtomicReference<String> failed = new AtomicReference<>();
        final Thread requests =
                Thread.ofVirtual().start(() -> send(channel, in, toService, failed));
        try {
            final ByteBuffer buffer = ByteBuffer.allocate(BUFFER);
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                try {
                    out.write(
                            buffer.array(),
                            buffer.arrayOffset() + buffer.position(),
                            buffer.remaining());
                    // Every read: a page held back is indistinguishable from a service that
                    // stopped.
                    out.flush();
                } catch (final IOException ex) {
                    throw new IOException("writing standard output failed: " + ex.getMessage(), ex);
                }
                // System.out keeps its failures to itself.
                if (out instanceof PrintStream print && print.checkError()) {
                    throw new IOException("writing standard output failed");
                }
                buffer.clear();
            }
            final String failure = failed.get();
            if (failure != null) {
                throw new IOException(failure);
            }
        } finally {
            requests.interrupt();
        }
    }

    /**
     * Sends the input to the service until its end; on a failure keeps it and stops the service's
     * way too, so the relay does not wait for an answer to a request never finished.
     */
    private static void send(
            final SocketChannel channel,
            final InputStream in,
            final OutputStream toService,
            final AtomicReference<String> failed) {
        final byte[] bytes = new byte[BUFFER];
        try {
            while (true) {
                final int count;
                try {
                    count = in.read(bytes);
                } catch (final IOException ex) {
                    failed.set("reading standard input failed: " + ex.getMessage());
                    return;
                }
                if (count < 0) {
                    return;
                }
                try {
                    toService.write(bytes, 0, count);
                } catch (final IOException ex) {
                    failed.set("sending to the service failed: " + ex.getMessage());
                    return;
                }
            }
        } finally {
            if (failed.get() != null) {
                try {
                    // Unblocks the relay's read, which then finds the failure.
                    channel.shutdownInput();
                } catch (final IOException ex) {
                    // Already closed.
                }
            }
            try {
                channel.shutdownOutput();
            } catch (final IOException ex) {
                // Already closed.
            }
        }
    }

    /**
     * Returns uid 0 only in the initial user namespace, where an owner of 0 is root; in another an
     * unmapped owner reads as the overflow uid and a mapped root is not the host's.
     */
    private static int rootAsSeenHere() throws IOException {
        final String map;
        // Through a stream: procfs reports a size of 0, which a sized read takes as all.
        try (InputStream file = Files.newInputStream(Path.of("/proc/self/uid_map"))) {
            map = new String(file.readAllBytes(), StandardCharsets.US_ASCII);
        }
        final String[] fields = map.strip().split("\\s+");
        if (fields.length == 3
                && "0".equals(fields[0])
                && "0".equals(fields[1])
                && "4294967295".equals(fields[2])) {
            return 0;
        }
        throw new IOException("root's sockets cannot be told from another's in a user namespace");
    }

    /** The transports installed for the account this runs as, described with its factors. */
    private static Transports installedTransports(
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits) {
        return () ->
                installed(
                        new org.fuin.porelo.app.mailbox.TransportDirectory(
                                org.fuin.porelo.wire.adapter.AdapterDirectory.account().roots()),
                        new org.fuin.porelo.core.process.ProcessCommandRunner(),
                        limits);
    }

    /**
     * Describes each usable transport of a directory once, by the one map the directory gives.
     *
     * @param directory Where the transports are found.
     * @param runner How a describe is run.
     * @param limits The factors of the account that asks.
     * @return Each transport's name to what it reported.
     * @throws IOException When the catalog or the factors cannot be read.
     */
    static Map<String, Reported> installed(
            final org.fuin.porelo.app.mailbox.TransportDirectory directory,
            final org.fuin.porelo.core.process.CommandRunner runner,
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits)
            throws IOException {
        final Map<String, Reported> described = new LinkedHashMap<>();
        final org.fuin.porelo.wire.LimitFactors factors;
        final Map<String, Path> found;
        try {
            factors = limits.get();
            found = directory.byName();
        } catch (final RuntimeException ex) {
            throw new IOException(String.valueOf(ex.getMessage()), ex);
        }
        for (final Map.Entry<String, Path> each : found.entrySet()) {
            described.put(each.getKey(), describe(runner, each.getValue(), factors));
        }
        return described;
    }

    /** Asks one transport, keeping a refusal or failure as the printable line it is. */
    static Reported describe(
            final org.fuin.porelo.core.process.CommandRunner runner,
            final Path adapter,
            final org.fuin.porelo.wire.LimitFactors limits) {
        try {
            return new Reported(
                    org.fuin.porelo.app.messaging.TransportDescription.socketsOf(
                            runner, adapter, limits),
                    null);
        } catch (final RuntimeException ex) {
            return new Reported(
                    Map.of(),
                    org.fuin.porelo.app.messaging.TransportDescription.shown(ex, adapter));
        }
    }

    /** Reads the host's file, which only root may have written. */
    private static Map<String, @Nullable Path> hostSockets() throws IOException {
        final byte[] bytes;
        try {
            bytes = RootOwnedFile.read(HOST_FILE, MOST_BYTES);
        } catch (final java.io.UncheckedIOException ex) {
            if (ex.getCause() instanceof NoSuchFileException missing) {
                throw missing;
            }
            throw ex.getCause();
        }
        return entries(new String(bytes, StandardCharsets.UTF_8));
    }

    /**
     * Reads the entries of a host's service list: each name with the absolute socket it is served
     * on. An entry without a socket is not served here and is left out; one that is misshapen, a
     * name given twice or a socket path that is no plain absolute path refuses the whole list.
     *
     * @param text The host's file.
     * @return Each served entry's name to its socket, in the file's order.
     * @throws IOException When the file is no service list.
     */
    static Map<String, Path> sockets(final String text) throws IOException {
        final Map<String, Path> served = new LinkedHashMap<>();
        entries(text)
                .forEach(
                        (name, path) -> {
                            if (path != null) {
                                served.put(name, path);
                            }
                        });
        return served;
    }

    /**
     * Reads every entry of a host's service list, a socketless one with {@code null}, so that a
     * name the host lists stops the lookup of an installed transport's.
     *
     * @param text The host's file.
     * @return Each entry's name to its socket or {@code null}, in the file's order.
     * @throws IOException When the file is no service list.
     */
    static Map<String, @Nullable Path> entries(final String text) throws IOException {
        final Object parsed;
        try {
            parsed = org.fuin.porelo.contracts.base.Json.parse(text);
        } catch (final RuntimeException ex) {
            throw new IOException("the host's file is not readable as JSON");
        }
        if (!(parsed instanceof Map<?, ?> file)) {
            throw new IOException("the host's file is not a JSON object");
        }
        final Object list = file.get("services");
        if (list == null) {
            return Map.of();
        }
        if (!(list instanceof java.util.List<?> entries) || entries.size() > MOST_ENTRIES) {
            throw new IOException("the host's service list is not a list of at most 64 entries");
        }
        final Map<String, @Nullable Path> served = new LinkedHashMap<>();
        for (final Object entry : entries) {
            if (!(entry instanceof Map<?, ?> row) || !(row.get("name") instanceof String name)) {
                throw new IOException("the host's service list holds an entry with no name");
            }
            if (!name.matches("[a-z0-9][a-z0-9-]{0,31}")) {
                throw new IOException("the host's service list holds a name that is no name");
            }
            if (served.containsKey(name) || seenWithoutSocket(entries, name) > 1) {
                throw new IOException("the host's service list names '" + name + "' twice");
            }
            final Object socket = row.get("socket");
            if (socket == null) {
                served.put(name, null);
                continue;
            }
            if (!(socket instanceof String path)
                    || path.chars().anyMatch(Character::isISOControl)
                    || !Path.of(path).isAbsolute()
                    || !Path.of(path).equals(Path.of(path).normalize())) {
                throw new IOException(
                        "the host's service list gives '" + name + "' a socket that is no path");
            }
            served.put(name, Path.of(path));
        }
        return served;
    }

    private static long seenWithoutSocket(final java.util.List<?> entries, final String name) {
        return entries.stream()
                .filter(each -> each instanceof Map<?, ?> row && name.equals(row.get("name")))
                .count();
    }

    private static int refuse(final PrintWriter err, final int code, final String message) {
        // On standard error, which ssh keeps apart: stdout carries the service's bytes alone.
        err.println("porelo: " + message.replaceAll("\\p{Cntrl}", "?"));
        err.flush();
        return code;
    }
}
