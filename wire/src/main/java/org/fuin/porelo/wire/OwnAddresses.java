package org.fuin.porelo.wire;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The IPv4 addresses that are a task's network's own: a packet to one of them never leaves the
 * task, so its firewall neither refuses nor counts it.
 *
 * <p>In {@code porelo-wire} because two separate programs agree on them: the nft hook records them
 * before the container's programs start, and the probe of the task's block reads the record. Later
 * is too late: a runtime with a network stack of its own takes the addresses out of the kernel's
 * table once it runs.
 */
public final class OwnAddresses {

    /** File name, inside the container's state directory: one address per line. */
    public static final String FILE = "addresses";

    /** The kernel's line that names an address, above the lines that say what it is. */
    private static final Pattern NAMED = Pattern.compile("\\s*\\|-- (\\d{1,3}(?:\\.\\d{1,3}){3})");

    /** The kernel's line that says the address above it is the namespace's own. */
    private static final Pattern OWN = Pattern.compile("\\s*/32 host LOCAL");

    private OwnAddresses() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads the kernel's table of a process's routes.
     *
     * @param proc Where the kernel shows its processes, {@code /proc}.
     * @param pid The process.
     * @return The table's text, for {@link #of}.
     * @throws IOException If it cannot be read.
     */
    public static String table(final Path proc, final long pid) throws IOException {
        // The kernel gives its size as 0, so it is read as a stream to its end.
        try (InputStream in = Files.newInputStream(proc.resolve(pid + "/net/fib_trie"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Reads the addresses out of {@code /proc/<pid>/net/fib_trie}.
     *
     * @param table The table's text.
     * @return The network's own addresses, the loopback's among them.
     */
    public static Set<String> of(final String table) {
        final Set<String> own = new TreeSet<>();
        String named = null;
        for (final String line : table.lines().toList()) {
            final Matcher address = NAMED.matcher(line);
            if (address.matches()) {
                named = address.group(1);
            } else if (named != null && OWN.matcher(line).matches()) {
                own.add(named);
            }
        }
        return Set.copyOf(own);
    }

    /**
     * Records the addresses for this account alone.
     *
     * @param state The task's state directory.
     * @param addresses The addresses.
     * @throws IOException If they cannot be written.
     */
    public static void write(final Path state, final Set<String> addresses) throws IOException {
        StateRecord.write(state, FILE, addresses.stream().sorted().toList());
    }

    /**
     * Takes the record of an earlier run away.
     *
     * @param state The task's state directory.
     * @throws IOException If it is there and cannot be removed.
     */
    public static void forget(final Path state) throws IOException {
        Files.deleteIfExists(state.resolve(FILE));
    }

    /**
     * Reads the recorded addresses.
     *
     * @param state The task's state directory.
     * @return The addresses; none where there is no record, so that nothing counts as the task's
     *     own.
     */
    public static Set<String> read(final Path state) {
        try {
            return Files.readAllLines(state.resolve(FILE), StandardCharsets.UTF_8).stream()
                    .filter(line -> !line.isBlank())
                    .collect(Collectors.toUnmodifiableSet());
        } catch (IOException ex) {
            return Set.of();
        }
    }
}
