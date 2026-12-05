package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The host's half of a task's forwarded port: where it listens, what it says first, and the line it
 * journals.
 *
 * <p><strong>Loopback only, never the wildcard.</strong> A listener on {@code 0.0.0.0} or {@code
 * ::} would hand the task's server to every machine that reaches this one. So the two loopback
 * addresses are bound by name and nothing else is: {@code 127.0.0.1} always, and {@code ::1} where
 * the machine has IPv6 loopback at all.
 */
final class PortForward {

    /** The lowest port a forward may take on this machine; below it are the system's services. */
    static final int LOWEST = 1024;

    /** The highest port there is. */
    static final int HIGHEST = 65535;

    /**
     * What the command says before the address: a page opened from it is the agent's code, run by
     * the person's browser with the person's reach.
     */
    static final String WARNING =
            "warning   A page opened from this address runs the agent's code in your browser,"
                    + " with your network and past the task's egress policy. Open it only to look"
                    + " at work you chose to look at.";

    private PortForward() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** Why a forward was not opened, said so that the person knows what to change. */
    static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        Refused(final String message) {
            super(message);
        }
    }

    /**
     * The host's listeners of one forward.
     *
     * @param channels The bound listeners, {@code 127.0.0.1} first.
     * @param port The port they share.
     */
    record Listeners(List<ServerSocketChannel> channels, int port) implements AutoCloseable {

        /**
         * Returns the addresses they are bound to.
         *
         * @return The addresses, in the order of the listeners.
         */
        List<InetSocketAddress> addresses() {
            final List<InetSocketAddress> bound = new ArrayList<>();
            for (final ServerSocketChannel channel : channels) {
                try {
                    bound.add((InetSocketAddress) channel.getLocalAddress());
                } catch (IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            }
            return List.copyOf(bound);
        }

        @Override
        public void close() {
            for (final ServerSocketChannel channel : channels) {
                try {
                    channel.close();
                } catch (IOException ex) {
                    // Nothing useful to do while giving the port back.
                }
            }
        }
    }

    /**
     * Checks the port in the task.
     *
     * @param port The port.
     * @throws Refused If it is not a port.
     */
    static void checkTaskPort(final int port) throws Refused {
        if (port < 1 || port > HIGHEST) {
            throw new Refused("the task's port " + port + " is not a port; give 1 to " + HIGHEST);
        }
    }

    /**
     * Checks the port on this machine.
     *
     * @param port The port, or {@code 0} for any free one.
     * @throws Refused If it is out of range or below {@link #LOWEST}.
     */
    static void checkLocalPort(final int port) throws Refused {
        if (port == 0) {
            return;
        }
        if (port < 0 || port > HIGHEST) {
            throw new Refused(
                    "local port " + port + " is not a port; give 0 or 1024 to " + HIGHEST);
        }
        if (port < LOWEST) {
            throw new Refused(
                    "local port "
                            + port
                            + " is below "
                            + LOWEST
                            + ", where this machine's own services listen; give --local "
                            + LOWEST
                            + " or above, or 0 for any free one");
        }
    }

    /**
     * Binds the host's listeners on loopback.
     *
     * @param port The port, or {@code 0} for any free one.
     * @return The listeners, which the caller closes.
     * @throws Refused If the port is below {@link #LOWEST} or taken on either address.
     */
    static Listeners listen(final int port) throws Refused {
        return listen(port, PortForward::hasIpv6Loopback);
    }

    /**
     * Binds the host's listeners on loopback, with IPv6 loopback present or not as told.
     *
     * @param port The port, or {@code 0} for any free one.
     * @param ipv6 Whether this machine has IPv6 loopback.
     * @return The listeners, which the caller closes.
     * @throws Refused If the port is below {@link #LOWEST} or taken on either address.
     */
    static Listeners listen(final int port, final java.util.function.BooleanSupplier ipv6)
            throws Refused {
        checkLocalPort(port);
        final List<ServerSocketChannel> bound = new ArrayList<>();
        try {
            final ServerSocketChannel v4 =
                    bind(StandardProtocolFamily.INET, InetAddress.ofLiteral("127.0.0.1"), port);
            bound.add(v4);
            final int chosen = ((InetSocketAddress) v4.getLocalAddress()).getPort();
            if (ipv6.getAsBoolean()) {
                bound.add(bind(StandardProtocolFamily.INET6, InetAddress.ofLiteral("::1"), chosen));
            }
            return new Listeners(List.copyOf(bound), chosen);
        } catch (Refused | IOException | RuntimeException ex) {
            new Listeners(bound, port).close();
            if (ex instanceof Refused refused) {
                throw refused;
            }
            throw new Refused("could not listen on local port " + port + ": " + ex.getMessage());
        }
    }

    private static ServerSocketChannel bind(
            final StandardProtocolFamily family, final InetAddress address, final int port)
            throws Refused, IOException {
        final ServerSocketChannel channel = ServerSocketChannel.open(family);
        try {
            channel.bind(new InetSocketAddress(address, port));
            return channel;
        } catch (BindException ex) {
            channel.close();
            throw new Refused(
                    "local port "
                            + port
                            + " is taken on "
                            + (address instanceof java.net.Inet6Address
                                    ? "::1"
                                    : address.getHostAddress())
                            + "; give another with --local, or 0 for any free one");
        } catch (IOException | RuntimeException ex) {
            channel.close();
            throw ex;
        }
    }

    /**
     * Returns whether this machine has IPv6 loopback, so that {@code ::1} can be bound at all.
     *
     * @return {@code true} when an interface carries {@code ::1}.
     */
    private static boolean hasIpv6Loopback() {
        try {
            return java.net.NetworkInterface.getByInetAddress(InetAddress.ofLiteral("::1")) != null;
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Returns how an address is written in a URL.
     *
     * @param address The address.
     * @return {@code 127.0.0.1:8080} or {@code [::1]:8080}.
     */
    static String hostPort(final InetSocketAddress address) {
        final InetAddress ip = address.getAddress();
        final String host =
                ip instanceof java.net.Inet6Address
                        ? "[" + (ip.isLoopbackAddress() ? "::1" : ip.getHostAddress()) + "]"
                        : ip.getHostAddress();
        return host + ":" + address.getPort();
    }

    /**
     * Says what the forward is: the warning first, then the addresses.
     *
     * @param out Where to say it.
     * @param container The task.
     * @param taskPort The port in the task.
     * @param local The host's ends.
     * @param journal Where the forward is journaled.
     */
    static void announce(
            final PrintWriter out,
            final String container,
            final int taskPort,
            final List<InetSocketAddress> local,
            final Path journal) {
        // The warning before the address: whoever reads only as far as the link has read it.
        out.println(WARNING);
        final List<String> urls = new ArrayList<>();
        for (final InetSocketAddress address : local) {
            urls.add("http://" + hostPort(address));
        }
        out.println(
                "forward   "
                        + String.join(" and ", urls)
                        + " -> port "
                        + taskPort
                        + " in "
                        + container);
        out.println(
                "          on this machine's loopback only; Ctrl+C or 'porelo task port "
                        + container
                        + " "
                        + taskPort
                        + " --stop' ends it, and so does stopping the task");
        out.println("journal   " + journal);
        out.flush();
    }

    /**
     * Returns one line of the journal, written by the host's half itself.
     *
     * @param event {@code opened} or {@code closed}.
     * @param container The task.
     * @param taskPort The port in the task.
     * @param local The host's ends.
     * @param via What closed it, or how it was opened.
     * @return The line, without its line break.
     */
    static String line(
            final String event,
            final String container,
            final int taskPort,
            final List<InetSocketAddress> local,
            final String via) {
        return line(
                event,
                container,
                taskPort,
                String.join(",", local.stream().map(PortForward::hostPort).toList()),
                identity(ProcessHandle.current()),
                via);
    }

    /**
     * Returns one line of the journal.
     *
     * <p>It names the host's half by its process id and start time, as {@link
     * org.fuin.porelo.wire.HelperPid} does: a half that was killed writes no {@code closed} line,
     * and the next forward of the port tells by them whether the one opened before still runs.
     *
     * @param event {@code opened} or {@code closed}.
     * @param container The task.
     * @param taskPort The port in the task.
     * @param local The host's ends, as the journal writes them.
     * @param host The host's half, as {@link #identity} writes it.
     * @param via What closed it, or how it was opened.
     * @return The line, without its line break.
     */
    static String line(
            final String event,
            final String container,
            final int taskPort,
            final String local,
            final String host,
            final String via) {
        return line(java.time.Instant.now(), event, container, taskPort, local, host)
                + " via="
                + via;
    }

    /** Returns a journal line up to the host's half, written at a given time. */
    private static String line(
            final java.time.Instant at,
            final String event,
            final String container,
            final int taskPort,
            final String local,
            final String host) {
        String machine;
        try {
            machine = java.nio.file.Files.readString(Path.of("/proc/sys/kernel/hostname")).strip();
        } catch (IOException | RuntimeException ex) {
            machine = "unknown";
        }
        return at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                + " "
                + event
                + " user="
                + System.getProperty("user.name")
                + " host="
                + machine
                + " task="
                + container
                + " task-port="
                + taskPort
                + " local="
                + local
                + " "
                + host;
    }

    /**
     * Returns the journal line of a connection refused because another account opened it.
     *
     * @param at When.
     * @param container The task.
     * @param taskPort The port in the task.
     * @param local The host's ends.
     * @param peer The refused peer's uid, or {@code unknown}.
     * @param unjournaled How many refusals before it were counted and not journaled.
     * @return The line, without its line break; it names the peer and nothing the peer sent.
     */
    static String refusedLine(
            final java.time.Instant at,
            final String container,
            final int taskPort,
            final List<InetSocketAddress> local,
            final String peer,
            final long unjournaled) {
        return line(
                        at,
                        "refused",
                        container,
                        taskPort,
                        String.join(",", local.stream().map(PortForward::hostPort).toList()),
                        identity(ProcessHandle.current()))
                + " peer="
                + peer
                + " unjournaled="
                + unjournaled;
    }

    /**
     * Returns the journal line of a forward's close, written by the host's half itself.
     *
     * @param container The task.
     * @param taskPort The port in the task.
     * @param local The host's ends.
     * @param unjournaled How many refused connections were counted and not journaled since the last
     *     refusal line, so that a flood that stopped, or one the close cut short, is counted.
     * @param via What closed it.
     * @return The line, without its line break.
     */
    static String closedLine(
            final String container,
            final int taskPort,
            final List<InetSocketAddress> local,
            final long unjournaled,
            final String via) {
        return line(
                        java.time.Instant.now(),
                        "closed",
                        container,
                        taskPort,
                        String.join(",", local.stream().map(PortForward::hostPort).toList()),
                        identity(ProcessHandle.current()))
                + " unjournaled="
                + unjournaled
                + " via="
                + via;
    }

    /**
     * Journals the connections a forward refused, bounded so that a flood of them cannot fill the
     * disk: at most one line per peer and minute, and at most {@link #LINES_PER_MINUTE} lines a
     * minute in all. A refusal not journaled is counted, and the count is written in the next line,
     * or in the forward's {@code closed} line when no next one comes.
     */
    static final class Refusals implements java.util.function.Consumer<String> {

        /** The most refusal lines one forward writes in a minute. */
        static final int LINES_PER_MINUTE = 16;

        private final Path journal;

        private final String container;

        private final int taskPort;

        private final List<InetSocketAddress> local;

        private final java.util.function.Supplier<java.time.Instant> clock;

        private final java.util.function.Consumer<IOException> failed;

        /** The minute the peers in {@link #journaled} belong to. */
        private long minute = Long.MIN_VALUE;

        /** The peers journaled in this minute; at most {@link #LINES_PER_MINUTE}. */
        private final java.util.Set<String> journaled = new java.util.HashSet<>();

        /** Refusals counted and not journaled since the last line. */
        private long unjournaled;

        /**
         * Constructor.
         *
         * @param journal The journal.
         * @param container The task.
         * @param taskPort The port in the task.
         * @param local The host's ends.
         * @param clock The time now.
         * @param failed Told when a line cannot be written; the connection is refused all the same.
         */
        Refusals(
                final Path journal,
                final String container,
                final int taskPort,
                final List<InetSocketAddress> local,
                final java.util.function.Supplier<java.time.Instant> clock,
                final java.util.function.Consumer<IOException> failed) {
            this.journal = journal;
            this.container = container;
            this.taskPort = taskPort;
            this.local = List.copyOf(local);
            this.clock = clock;
            this.failed = failed;
        }

        /**
         * Returns the refusals counted and not journaled since the last line, and starts the count
         * anew: the close of the forward writes them.
         *
         * @return The count.
         */
        synchronized long drain() {
            final long counted = unjournaled;
            unjournaled = 0;
            return counted;
        }

        @Override
        public synchronized void accept(final String peer) {
            final java.time.Instant now = clock.get();
            final long current = Math.floorDiv(now.getEpochSecond(), 60);
            if (current != minute) {
                minute = current;
                journaled.clear();
            }
            if (journaled.size() >= LINES_PER_MINUTE || !journaled.add(peer)) {
                unjournaled++;
                return;
            }
            try {
                journal(journal, refusedLine(now, container, taskPort, local, peer, unjournaled));
                unjournaled = 0;
            } catch (IOException ex) {
                unjournaled++;
                failed.accept(ex);
            }
        }
    }

    /**
     * Returns how the journal names a process: its id and its start time.
     *
     * @param process The process.
     * @return {@code pid=<id> started=<epoch millis>}, the start time empty where it is unknown.
     */
    static String identity(final ProcessHandle process) {
        return "pid="
                + process.pid()
                + " started="
                + process.info()
                        .startInstant()
                        .map(instant -> String.valueOf(instant.toEpochMilli()))
                        .orElse("");
    }

    /**
     * A forward the journal names as opened and names no close of.
     *
     * @param local The host's ends, as the journal wrote them.
     * @param pid The host's half's process id.
     * @param started Its start time, in epoch milliseconds.
     */
    record Unclosed(String local, long pid, long started) {

        /**
         * Returns whether the host's half still runs: the id is held by a process that started when
         * it did.
         *
         * @return {@code true} while it runs.
         */
        boolean alive() {
            return ProcessHandle.of(pid)
                    .filter(
                            handle ->
                                    handle.info()
                                            .startInstant()
                                            .map(instant -> instant.toEpochMilli() == started)
                                            .orElse(false))
                    .isPresent();
        }

        /**
         * Returns how the journal names its host's half.
         *
         * @return {@code pid=<id> started=<epoch millis>}.
         */
        String host() {
            return "pid=" + pid + " started=" + started;
        }
    }

    /**
     * Returns the forwards of one task's port the journal names as opened and not closed.
     *
     * @param journal The journal.
     * @param container The task.
     * @param taskPort The port in the task.
     * @return Them, oldest first; none when there is no journal.
     * @throws IOException If the journal cannot be read, or is a link.
     */
    static List<Unclosed> unclosed(final Path journal, final String container, final int taskPort)
            throws IOException {
        if (!java.nio.file.Files.exists(journal, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        final String text;
        try (java.nio.channels.SeekableByteChannel channel =
                        java.nio.file.Files.newByteChannel(
                                journal,
                                java.util.Set.of(
                                        java.nio.file.StandardOpenOption.READ,
                                        java.nio.file.LinkOption.NOFOLLOW_LINKS));
                java.io.InputStream in = java.nio.channels.Channels.newInputStream(channel)) {
            text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        final java.util.Map<String, Unclosed> open = new java.util.LinkedHashMap<>();
        for (final String each : text.split("\n")) {
            final String[] words = each.split(" ");
            if (words.length < 2) {
                continue;
            }
            final java.util.Map<String, String> fields = new java.util.HashMap<>();
            for (int index = 2; index < words.length && !words[index].startsWith("via="); index++) {
                final int equals = words[index].indexOf('=');
                if (equals > 0) {
                    fields.put(
                            words[index].substring(0, equals), words[index].substring(equals + 1));
                }
            }
            if (!container.equals(fields.get("task"))
                    || !String.valueOf(taskPort).equals(fields.get("task-port"))) {
                continue;
            }
            final Unclosed named;
            try {
                named =
                        new Unclosed(
                                fields.getOrDefault("local", ""),
                                Long.parseLong(fields.getOrDefault("pid", "")),
                                Long.parseLong(fields.getOrDefault("started", "")));
            } catch (NumberFormatException ex) {
                // No identity to tell it by: nothing to say about it.
                continue;
            }
            if ("opened".equals(words[1])) {
                open.put(named.host(), named);
            } else if ("closed".equals(words[1])) {
                open.remove(named.host());
            }
        }
        return List.copyOf(open.values());
    }

    /**
     * Journals the close of every forward of one task's port whose host's half is gone without
     * writing it: one killed, or ended with its machine.
     *
     * @param journal The journal.
     * @param container The task.
     * @param taskPort The port in the task.
     * @return How many closes it wrote.
     * @throws IOException If the journal cannot be read or written.
     */
    static int closeLost(final Path journal, final String container, final int taskPort)
            throws IOException {
        int written = 0;
        for (final Unclosed lost : unclosed(journal, container, taskPort)) {
            if (!lost.alive()) {
                journal(
                        journal,
                        line("closed", container, taskPort, lost.local(), lost.host(), "lost"));
                written++;
            }
        }
        return written;
    }

    /**
     * Appends one line to the journal, which is created owner-only and never followed as a link.
     *
     * @param journal The journal.
     * @param line The line.
     * @throws IOException If it cannot be written, or is a link; a forward that cannot be journaled
     *     is not opened.
     */
    static void journal(final Path journal, final String line) throws IOException {
        org.fuin.porelo.wire.Directories.create(journal.getParent());
        try (java.nio.channels.SeekableByteChannel channel =
                java.nio.file.Files.newByteChannel(
                        journal,
                        java.util.Set.of(
                                java.nio.file.StandardOpenOption.CREATE,
                                java.nio.file.StandardOpenOption.WRITE,
                                java.nio.file.StandardOpenOption.APPEND,
                                java.nio.file.LinkOption.NOFOLLOW_LINKS),
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "rw-------")))) {
            final java.nio.ByteBuffer bytes =
                    java.nio.charset.StandardCharsets.UTF_8.encode(line + "\n");
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
        }
    }
}
