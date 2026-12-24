package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.config.XdgPaths;

/** The files a test's machine shows of the person's memory, below the test's own directory. */
final class MemorySlice {

    private static final long MIB = 1024L * 1024;

    private MemorySlice() {}

    /**
     * Gives the person a bound of 8 GiB.
     *
     * @param context The test's machine.
     * @param free How much of it is free, in MiB.
     */
    static void free(final PoreloContext context, final long free) throws IOException {
        final Path slice =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .data()
                                .resolve(
                                        "host/sys/fs/cgroup/user.slice/user-"
                                                + XdgPaths.uid()
                                                + ".slice"));
        Files.writeString(slice.resolve("memory.max"), 8192 * MIB + "\n");
        Files.writeString(slice.resolve("memory.current"), (8192 - free) * MIB + "\n");
        Files.writeString(slice.resolve("memory.stat"), "file 0\nshmem 0\nslab_reclaimable 0\n");
    }
}
