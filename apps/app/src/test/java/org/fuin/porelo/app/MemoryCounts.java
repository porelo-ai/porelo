package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.MemoryGroup;

/**
 * The kernel's memory counts of one task and of its person, as a test's machine shows them below
 * the test's own directory: a task held to 256 MiB, its container in the group podman makes.
 */
public final class MemoryCounts {

    private final Path host;

    private final long pid;

    private Path scope;

    private final Path slice;

    /**
     * Writes both with nothing reached.
     *
     * @param context The test's machine.
     * @param pid The process id its runtime gives for the task.
     */
    public MemoryCounts(final PoreloContext context, final long pid) throws IOException {
        this.pid = pid;
        host = context.paths().xdg().data().resolve("host");
        final String person = "user.slice/user-" + XdgPaths.uid() + ".slice";
        final String task = person + "/user@.service/user.slice/libpod-" + pid + ".scope";
        slice = host.resolve("sys/fs/cgroup").resolve(person);
        scope = host.resolve("sys/fs/cgroup").resolve(task);
        held(task + "/container");
        person(0);
    }

    private void held(final String membership) throws IOException {
        final Path process = Files.createDirectories(host.resolve("proc/" + pid));
        Files.writeString(process.resolve("cgroup"), "0::/" + membership + "\n");
        Files.createDirectories(scope);
        Files.writeString(scope.resolve("memory.max"), "268435456\n");
        task(0, 0);
    }

    /** Holds the task by a slice of its own instead, as a gVisor container is. */
    public void bySlice(final String id) throws IOException {
        final String own =
                "user.slice/user-" + XdgPaths.uid() + ".slice/" + MemoryGroup.sliceOf(id);
        scope = host.resolve("sys/fs/cgroup").resolve(own);
        held(own + "/libpod-" + id + ".scope");
    }

    /** Says how often the task's own limit was reached, and how many of its processes ended. */
    public void task(final long reached, final long ended) throws IOException {
        Files.writeString(
                scope.resolve("memory.events.local"), "oom " + reached + "\noom_kill 0\n");
        Files.writeString(
                scope.resolve("memory.events"), "oom " + reached + "\noom_kill " + ended + "\n");
    }

    /** Says how often the person's bound was reached. */
    public void person(final long reached) throws IOException {
        Files.writeString(
                slice.resolve("memory.events.local"), "oom " + reached + "\noom_kill 0\n");
    }

    /** Takes the person's counts away. */
    public void unreadablePerson() throws IOException {
        Files.delete(slice.resolve("memory.events.local"));
    }

    /** Leaves the task's counts and no process, as the end of a gVisor container does. */
    public void empty() throws IOException {
        Files.writeString(scope.resolve("cgroup.events"), "populated 0\nfrozen 0\n");
    }

    /** Takes the task's counts away, as its container's stop does. */
    public void stopped() throws IOException {
        for (final String file :
                new String[] {"memory.events.local", "memory.events", "memory.max"}) {
            Files.delete(scope.resolve(file));
        }
        Files.delete(scope);
    }
}
