package org.fuin.porelo.wire;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The network interfaces a task's firewall stands on: every one of the task's namespace but the
 * loopback.
 *
 * <p>In {@code porelo-wire} because two separate programs agree on them: the nft hook reads them in
 * the task's namespace, which exists only once the container does, fills them into the rules and
 * records them; the comparison of the loaded rules fills the recorded ones into the same rules.
 *
 * <p>A name reaches a ruleset and nothing else, and only one made of letters, digits, {@code .},
 * {@code _} and {@code -} does: every other refuses the task.
 */
public final class EgressInterfaces {

    /** File name, inside the container's state directory: one name per line. */
    public static final String FILE = "interfaces";

    /** What stands for the names in a prepared ruleset; no ruleset loads with it in place. */
    public static final String PLACEHOLDER = "@INTERFACES@";

    private static final String LOOPBACK = "lo";

    /** The kernel's table opens with two lines of headings. */
    private static final int HEADINGS = 2;

    /** Nothing nft reads as anything but a name; no name of the kernel's is longer. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,15}");

    private EgressInterfaces() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads the kernel's table of a process's network interfaces.
     *
     * @param proc Where the kernel shows its processes, {@code /proc}.
     * @param pid The process.
     * @return The table's text, for {@link #of}.
     * @throws IOException If it cannot be read.
     */
    public static String table(final Path proc, final long pid) throws IOException {
        // The kernel gives its size as 0, so it is read as a stream to its end.
        try (InputStream in = Files.newInputStream(proc.resolve(pid + "/net/dev"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Reads the names out of {@code /proc/<pid>/net/dev}.
     *
     * @param table The table's text.
     * @return The names but the loopback's, sorted.
     * @throws IOException If there is none, or one is no name a ruleset may carry.
     */
    public static List<String> of(final String table) throws IOException {
        final List<String> names = new ArrayList<>();
        for (final String line : table.lines().skip(HEADINGS).toList()) {
            // The last colon ends the name, which may hold one of its own; no counter does.
            final int end = line.lastIndexOf(':');
            // A line that names none is refused as such a name is, never passed over.
            final String name = end < 0 ? line : line.substring(0, end).strip();
            if (!LOOPBACK.equals(name)) {
                names.add(name);
            }
        }
        if (names.isEmpty()) {
            throw new IOException(
                    "The task's network has no network interface but its loopback, so its firewall"
                            + " has nothing to stand on");
        }
        return checked(names);
    }

    /**
     * Fills the names into a prepared ruleset.
     *
     * @param ruleset The ruleset.
     * @param names The names, as {@link #of} or {@link #read} returned them.
     * @return The ruleset as it is loaded.
     * @throws IOException If the ruleset does not name its interfaces' place exactly once.
     */
    public static String filled(final String ruleset, final List<String> names) throws IOException {
        final int at = ruleset.indexOf(PLACEHOLDER);
        if (at < 0 || ruleset.indexOf(PLACEHOLDER, at + 1) >= 0) {
            throw new IOException(
                    "The prepared ruleset does not say once where the task's interfaces go");
        }
        return ruleset.replace(
                PLACEHOLDER,
                checked(names).stream()
                        .map(name -> '"' + name + '"')
                        .collect(Collectors.joining(", ")));
    }

    /**
     * Records the names beside the rules they were filled into, for this account alone.
     *
     * @param state The task's state directory.
     * @param names The names.
     * @throws IOException If they cannot be written.
     */
    public static void write(final Path state, final List<String> names) throws IOException {
        final Path staged = state.resolve("." + FILE + ".tmp");
        Files.deleteIfExists(staged);
        // Written by a hook, under whatever umask the container runtime has; this says its own.
        try (var channel =
                Files.newByteChannel(
                        staged,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            final ByteBuffer text =
                    ByteBuffer.wrap(
                            (String.join("\n", checked(names)) + "\n")
                                    .getBytes(StandardCharsets.UTF_8));
            while (text.hasRemaining()) {
                channel.write(text);
            }
        }
        Files.move(
                staged,
                state.resolve(FILE),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Reads the recorded names.
     *
     * @param state The task's state directory.
     * @return The names, sorted.
     * @throws IOException If the record is missing, empty, holds anything but such names or one of
     *     them twice.
     */
    public static List<String> read(final Path state) throws IOException {
        final List<String> names = Files.readAllLines(state.resolve(FILE), StandardCharsets.UTF_8);
        if (names.isEmpty()) {
            throw new IOException("The record of the task's network interfaces names none");
        }
        if (Set.copyOf(names).size() != names.size()) {
            throw new IOException("The record of the task's network interfaces names one twice");
        }
        return checked(names);
    }

    /** Refuses every name a ruleset may not carry, and sorts them. */
    private static List<String> checked(final List<String> names) throws IOException {
        for (final String name : names) {
            if (!NAME.matcher(name).matches()) {
                throw new IOException(
                        "The task has a network interface whose name the firewall's rules may not"
                                + " carry");
            }
        }
        return names.stream().sorted().toList();
    }
}
