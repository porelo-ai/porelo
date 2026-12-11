package org.fuin.porelo.shield;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * The connections a start's probe of the network block makes on purpose, so no clearance watcher
 * asks about them: each by protocol, destination and port, and only within the time the probe ran.
 *
 * <p>Written by the host into the task's own state directory before the probe runs, and read on
 * every refused connection, by a watcher already running and by one started later that replays the
 * task's events: what the record covers is decided by when the packet was stopped, not by when it
 * was read. A connection to the same destination outside the window is asked about as any other.
 *
 * <p><strong>Appended, never rewritten,</strong> as the task's grants are: two starts of the same
 * task cannot lose each other's lines, and nothing reads the file to write it.
 */
public final class ProbeWindows {

    /** Name of the file in a task's state directory. */
    public static final String FILE = "probe-windows";

    /** The tag of a line that ends a probe's windows. */
    private static final String CLOSED = "closed";

    private ProbeWindows() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * One destination a probe reaches for on purpose, and when.
     *
     * @param protocol {@code tcp} or {@code udp}.
     * @param destination The address, as a refused connection names it.
     * @param port The port.
     * @param from When the probe may begin.
     * @param until When it has ended at the latest.
     */
    public record Window(
            String protocol, String destination, int port, Instant from, Instant until) {

        /**
         * Tells whether a refused connection is this one.
         *
         * @param protocol Its protocol.
         * @param destination Its destination.
         * @param port Its port.
         * @param at When it was stopped.
         * @return Whether it is.
         */
        public boolean covers(
                final String protocol, final String destination, final int port, final Instant at) {
            return this.protocol.equals(protocol)
                    && sameAddress(this.destination, destination.strip())
                    && this.port == port
                    && !at.isBefore(from)
                    && !at.isAfter(until);
        }

        /**
         * Whether two addresses are one: IPv6 literals by their value, since the probe and the
         * reader of refused packets write one in different forms.
         */
        private static boolean sameAddress(final String recorded, final String refused) {
            if (recorded.equals(refused)) {
                return true;
            }
            if (!recorded.contains(":") || !refused.contains(":")) {
                return false;
            }
            try {
                return java.net.InetAddress.ofLiteral(recorded)
                        .equals(java.net.InetAddress.ofLiteral(refused));
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }

        private String line() {
            return String.join(
                    "\t",
                    protocol,
                    destination,
                    String.valueOf(port),
                    from.toString(),
                    until.toString());
        }
    }

    /**
     * Records the windows of one probe, before it runs.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param windows The probe's destinations.
     * @throws IOException When they cannot be written; the probe then does not run, since its own
     *     connections would be asked about.
     */
    public static void add(final Path stateDirectory, final List<Window> windows)
            throws IOException {
        final StringBuilder text = new StringBuilder();
        for (final Window window : windows) {
            text.append(window.line()).append('\n');
        }
        Files.writeString(
                stateDirectory.resolve(FILE),
                text.toString(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /**
     * Ends the windows of one probe once it returned: a connection after that is asked about,
     * whatever deadline the windows were written with.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param from When the probe's windows begin, as they were written.
     * @param at When it returned.
     * @throws IOException When that cannot be written; the windows then end at their deadline.
     */
    public static void close(final Path stateDirectory, final Instant from, final Instant at)
            throws IOException {
        Files.writeString(
                stateDirectory.resolve(FILE),
                String.join("\t", CLOSED, from.toString(), at.toString()) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /**
     * Tells whether a refused connection was one a probe made on purpose.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param protocol The connection's protocol.
     * @param destination Its destination.
     * @param port Its port.
     * @param at When it was stopped.
     * @return Whether a window covers it; {@code false} when the record cannot be read, so the
     *     connection is asked about as any other.
     */
    public static boolean covers(
            final Path stateDirectory,
            final String protocol,
            final String destination,
            final int port,
            final Instant at) {
        final Path file = stateDirectory.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            final java.util.Map<Instant, Instant> closed = new java.util.HashMap<>();
            for (final String line : lines) {
                final String[] fields = line.split("\t", -1);
                if (fields.length == 3 && CLOSED.equals(fields[0])) {
                    try {
                        closed.merge(
                                Instant.parse(fields[1]),
                                Instant.parse(fields[2]),
                                (one, other) -> one.isBefore(other) ? one : other);
                    } catch (DateTimeParseException ex) {
                        // An unreadable end ends nothing; the window's deadline still does.
                    }
                }
            }
            for (final String line : lines) {
                final Window window = parse(line);
                if (window == null) {
                    continue;
                }
                final Instant end = closed.get(window.from());
                if (end != null && at.isAfter(end)) {
                    continue;
                }
                if (window.covers(protocol, destination, port, at)) {
                    return true;
                }
            }
            return false;
        } catch (IOException ex) {
            return false;
        }
    }

    private static @org.jspecify.annotations.Nullable Window parse(final String line) {
        final String[] fields = line.split("\t", -1);
        if (fields.length != 5) {
            return null;
        }
        try {
            return new Window(
                    fields[0],
                    fields[1],
                    Integer.parseInt(fields[2]),
                    Instant.parse(fields[3]),
                    Instant.parse(fields[4]));
        } catch (NumberFormatException | DateTimeParseException ex) {
            return null;
        }
    }
}
