package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.core.config.RealAccount;
import org.fuin.porelo.core.config.XdgPaths;
import org.jspecify.annotations.Nullable;

/**
 * One group of processes as the kernel counts its memory: how often the group's own limit was
 * reached with nothing left to take back, and how many of its processes were ended for memory.
 *
 * <p>The limit's count is the group's own ({@code memory.events.local}), so it rises only where the
 * limit was reached; the ended processes are counted with those of the groups below it. A count
 * that cannot be read is {@code null}, never zero.
 */
public final class MemoryGroup {

    private static final String MOUNT = "sys/fs/cgroup";

    /** Where the OCI runtime puts a container's processes, below the group podman limits. */
    private static final String INNER = "container";

    private static final Pattern SLICE = Pattern.compile("porelo-[0-9a-f]{64}\\.slice");

    private final Path folder;

    /**
     * Reads one group.
     *
     * @param folder Its folder in the control group file system.
     */
    public MemoryGroup(final Path folder) {
        this.folder = folder;
    }

    /**
     * Returns where the kernel's files of this machine are looked for.
     *
     * @param xdg The account's directories; where the real account is refused, as in a unit test,
     *     the files are looked for below its data directory.
     * @return The root of the file system they are in.
     */
    public static Path machine(final XdgPaths xdg) {
        return RealAccount.refused() ? xdg.data().resolve("host") : Path.of("/");
    }

    /**
     * Returns the group a container's limit is set on.
     *
     * @param machine Where the kernel's files are, from {@link #machine}.
     * @param pid The host's process id of the container's first process.
     * @return The group, or {@code null} when it cannot be read.
     */
    public static @Nullable MemoryGroup ofContainer(final Path machine, final long pid) {
        final String membership;
        try {
            membership = WorkerLimits.read(machine.resolve("proc/" + pid + "/cgroup")).strip();
        } catch (final IOException ex) {
            return null;
        }
        if (!membership.startsWith("0::/") || membership.contains("\n")) {
            return null;
        }
        final Path mount = machine.resolve(MOUNT);
        final Path group = mount.resolve(membership.substring(4)).normalize();
        if (!group.startsWith(mount) || group.equals(mount)) {
            return null;
        }
        final Path parent = group.getParent();
        final boolean bounded =
                parent != null
                        && parent.getFileName() != null
                        && SLICE.matcher(parent.getFileName().toString()).matches();
        return new MemoryGroup(
                parent != null && (bounded || group.endsWith(INNER)) ? parent : group);
    }

    /**
     * Names the slice that holds one container's memory limit where its runtime holds none itself.
     * It lies in {@link Scope#SLICE} and outlives the scope the container runs in.
     *
     * @param id The container's id.
     * @return The slice's unit name.
     */
    public static String sliceOf(final String id) {
        final String name = "porelo-" + id + ".slice";
        if (!SLICE.matcher(name).matches()) {
            throw new IllegalArgumentException("no container's id");
        }
        return name;
    }

    /**
     * Says whether the group is the slice {@link #sliceOf} names. Its processes are the runtime's
     * own, so none of them can be ended for memory and the task go on.
     *
     * @return {@code true} for such a slice.
     */
    public boolean ownSlice() {
        return SLICE.matcher(String.valueOf(folder.getFileName())).matches();
    }

    /**
     * Returns the group's folder.
     *
     * @return The folder.
     */
    public Path folder() {
        return folder;
    }

    /**
     * Says whether the group is known to be gone, not merely unreadable.
     *
     * @return {@code true} once its folder is not there.
     */
    public boolean gone() {
        return Files.notExists(folder);
    }

    /**
     * Says whether the group is known to be there with no process left in it or below it.
     *
     * @return {@code true} once the kernel says so; {@code false} too where it cannot be read.
     */
    public boolean empty() {
        return Long.valueOf(0).equals(counted("cgroup.events", "populated"));
    }

    /**
     * Returns how often the group's own limit was reached with nothing left to take back.
     *
     * @return The count, or {@code null} when it cannot be read.
     */
    public @Nullable Long reached() {
        return counted("memory.events.local", "oom");
    }

    /**
     * Returns how many processes of the group and of those below it the kernel ended for memory,
     * whichever limit was reached.
     *
     * @return The count, or {@code null} when it cannot be read.
     */
    public @Nullable Long ended() {
        return counted("memory.events", "oom_kill");
    }

    /**
     * Returns the group's own limit.
     *
     * @return The bytes, or {@code null} when it has none or it cannot be read.
     */
    public @Nullable Long limit() {
        try {
            return Long.valueOf(WorkerLimits.read(folder.resolve("memory.max")).strip());
        } catch (final IOException | NumberFormatException ex) {
            return null;
        }
    }

    /**
     * Writes a limit as a person sets it, in the largest unit it is whole in.
     *
     * @param bytes The limit.
     * @return Such as {@code 8g} or {@code 256m}.
     */
    public static String written(final long bytes) {
        long value = bytes;
        String unit = "";
        for (final String next : new String[] {"k", "m", "g"}) {
            if (value == 0 || value % 1024 != 0) {
                break;
            }
            value /= 1024;
            unit = next;
        }
        return value + unit;
    }

    private @Nullable Long counted(final String file, final String name) {
        try {
            final Matcher line =
                    Pattern.compile("(?m)^" + name + " ([0-9]{1,18})$")
                            .matcher(WorkerLimits.read(folder.resolve(file)));
            return line.find() ? Long.valueOf(line.group(1)) : null;
        } catch (final IOException ex) {
            return null;
        }
    }
}
