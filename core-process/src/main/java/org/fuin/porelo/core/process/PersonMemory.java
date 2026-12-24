package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.core.config.XdgPaths;
import org.jspecify.annotations.Nullable;

/**
 * The memory one person may use on this machine, as the kernel holds it for the account's slice,
 * and whether one more task fits.
 *
 * <p>A host gives each person's slice a fixed bound; a person's own computer has none, and then
 * nothing is weighed. The answer is one for the moment it is asked: tasks grow afterward, and the
 * kernel holds the bound itself.
 */
public final class PersonMemory {

    /**
     * What a task with its agent at rest takes: about 75 MiB for its helpers and up to 375 MiB for
     * the largest agent, both measured.
     */
    public static final long AT_REST = 512L * 1024 * 1024;

    private static final long MIB = 1024L * 1024;

    private static final long GIB = 1024L * MIB;

    private final Path slice;

    /**
     * Reads the bound of one slice.
     *
     * @param slice The slice's folder in the control group file system.
     */
    public PersonMemory(final Path slice) {
        this.slice = slice;
    }

    /**
     * Returns the memory of the account this process runs as.
     *
     * @param xdg The account's directories; where the real account is refused, as in a unit test,
     *     the kernel's files are looked for below its data directory.
     * @return Its memory.
     */
    public static PersonMemory ofAccount(final XdgPaths xdg) {
        return new PersonMemory(
                MemoryGroup.machine(xdg)
                        .resolve("sys/fs/cgroup/user.slice/user-" + XdgPaths.uid() + ".slice"));
    }

    /**
     * Returns the bound.
     *
     * @return The most bytes the person may use, or empty when there is none or it cannot be read.
     */
    public OptionalLong bound() {
        try {
            final String max = read("memory.max");
            return "max".equals(max)
                    ? OptionalLong.empty()
                    : OptionalLong.of(number("memory.max", max));
        } catch (final IOException ex) {
            return OptionalLong.empty();
        }
    }

    /**
     * Returns how often the person's bound was reached with nothing left to take back.
     *
     * @return The count, or {@code null} when it cannot be read.
     */
    public @Nullable Long reached() {
        return new MemoryGroup(slice).reached();
    }

    /**
     * Says why one more task does not fit.
     *
     * @param limit The most the task may use, in bytes; it never needs more than that.
     * @return The refusal, naming the bound, what is in use and what is free, or why they cannot be
     *     read; {@code null} when the task fits or the person has no bound.
     */
    public @Nullable String refusal(final long limit) {
        final long bound;
        final long used;
        try {
            // Known not to be there, not merely unreadable: this machine sets no bound.
            if (Files.notExists(slice.resolve("memory.max"))) {
                return null;
            }
            final String max = read("memory.max");
            if ("max".equals(max)) {
                return null;
            }
            bound = number("memory.max", max);
            used = used();
        } catch (final IOException ex) {
            return "how much memory you may use on this machine cannot be read, so no task is"
                    + " started: "
                    + ex.getMessage();
        }
        final long free = Math.max(0, bound - used);
        final long reserve = Math.min(AT_REST, limit);
        return free >= reserve
                ? null
                : "you may use "
                        + size(bound)
                        + " of memory on this machine; "
                        + size(used)
                        + " are in use and "
                        + size(free)
                        + " are free, and a task needs "
                        + size(reserve)
                        + " to start; stop a task, then start this one again";
    }

    /** What is in use, less what the kernel gives back by itself when memory is short. */
    private long used() throws IOException {
        final long current = number("memory.current", read("memory.current"));
        final String stat = read("memory.stat");
        // Shared memory counts as file cache there, and no shortage gives it back.
        final long cache = Math.max(0, counted(stat, "file") - counted(stat, "shmem"));
        return Math.max(0, current - cache - counted(stat, "slab_reclaimable"));
    }

    private long counted(final String stat, final String name) throws IOException {
        final Matcher line = Pattern.compile("(?m)^" + name + " (.*)$").matcher(stat);
        if (!line.find()) {
            throw new IOException(slice.resolve("memory.stat") + " has no line '" + name + "'");
        }
        return number("memory.stat", line.group(1));
    }

    private long number(final String file, final String text) throws IOException {
        try {
            return Long.parseLong(text);
        } catch (final NumberFormatException ex) {
            throw new IOException(slice.resolve(file) + " holds no number of bytes", ex);
        }
    }

    private String read(final String file) throws IOException {
        final Path path = slice.resolve(file);
        try {
            return WorkerLimits.read(path).strip();
        } catch (final IOException ex) {
            // An access refusal's message is the file alone, so its kind is said beside it.
            throw new IOException(
                    ex.getClass().getSimpleName() + " at " + path + ": " + ex.getMessage(), ex);
        }
    }

    private static String size(final long bytes) {
        return bytes < GIB
                ? bytes / MIB + " MiB"
                : String.format(Locale.ROOT, "%.1f GiB", (double) bytes / GIB);
    }
}
