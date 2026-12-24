package org.fuin.porelo.core.process;

import java.nio.file.Path;
import org.fuin.porelo.core.config.XdgPaths;
import org.jspecify.annotations.Nullable;

/**
 * Tells a program that something it started was ended for memory, and which bound was reached, from
 * the kernel's counts of the group both run in. An exit code does not: git's big work is done by
 * children, and the git that waits for them ends with a code of its own.
 */
public final class OwnMemory {

    /**
     * The counts at one moment, each {@code null} when it cannot be read.
     *
     * @param ended How many processes of the group were ended for memory.
     * @param reached How often the group's own limit was reached.
     * @param person How often the person's bound was reached.
     */
    public record Counts(@Nullable Long ended, @Nullable Long reached, @Nullable Long person) {}

    private final @Nullable MemoryGroup group;

    private final PersonMemory person;

    /**
     * Reads the counts of one group.
     *
     * @param group The program's group, or {@code null} when it is not known: nothing is told then.
     * @param person The memory of the person it runs for.
     */
    public OwnMemory(final @Nullable MemoryGroup group, final PersonMemory person) {
        this.group = group;
        this.person = person;
    }

    /**
     * Returns the memory of this very process and of what it starts.
     *
     * @param xdg The account's directories.
     * @return Its memory.
     */
    public static OwnMemory ofThisProcess(final XdgPaths xdg) {
        final Path machine = MemoryGroup.machine(xdg);
        return new OwnMemory(
                MemoryGroup.ofContainer(machine, ProcessHandle.current().pid()),
                PersonMemory.ofAccount(xdg));
    }

    /**
     * Reads the counts, to be compared with later ones.
     *
     * @return The counts now.
     */
    public Counts now() {
        return group == null
                ? new Counts(null, null, null)
                : new Counts(group.ended(), group.reached(), person.reached());
    }

    /**
     * Says why something was ended for memory since earlier counts.
     *
     * @param before The earlier counts.
     * @return The bound that was reached, or {@code null} when nothing is known to have been ended.
     */
    public @Nullable String reason(final Counts before) {
        final Counts now = now();
        if (group == null || !rose(before.ended(), now.ended())) {
            return null;
        }
        if (rose(before.reached(), now.reached())) {
            final Long limit = group.limit();
            return limit == null
                    ? "its own memory limit was reached"
                    : "its own memory limit of " + MemoryGroup.written(limit) + " was reached";
        }
        if (rose(before.person(), now.person())) {
            return "the memory limit of this account on the host was reached";
        }
        // Without all counts it is not known that no bound was reached.
        return before.reached() == null
                        || now.reached() == null
                        || before.person() == null
                        || now.person() == null
                ? "memory ran out"
                : "the machine had no memory left";
    }

    private static boolean rose(final @Nullable Long before, final @Nullable Long now) {
        return before != null && now != null && now > before;
    }
}
