package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** Verifies a bounded helper's kernel limits before it reads untrusted input. */
public final class WorkerLimits {

    /** Total process memory, including the runtime and native allocations. */
    public static final long MEMORY_BYTES = 256L * 1024 * 1024;

    /** Cumulative CPU seconds for every thread of the importer process. */
    public static final int CPU_SECONDS = 5;

    private static final Pattern CPU =
            Pattern.compile("(?m)^Max cpu time\\s+([0-9]+)\\s+([0-9]+)\\s+seconds\\s*$");

    private WorkerLimits() {}

    /**
     * Checks the current process's CPU, memory and swap bounds.
     *
     * @throws IOException When effective enforcement is absent or cannot be read.
     */
    public static void verify() throws IOException {
        verify(WorkerLimits::read);
    }

    /** Reads virtual kernel files through a stream; their reported length can be zero. */
    static String read(Path path) throws IOException {
        try (final var input = Files.newInputStream(path)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @FunctionalInterface
    interface Reading {
        String read(Path path) throws IOException;
    }

    static void verify(Reading files) throws IOException {
        try {
            final var cpu = CPU.matcher(files.read(Path.of("/proc/self/limits")));
            if (!cpu.find() || !cpuBound(cpu.group(1)) || !cpuBound(cpu.group(2))) {
                throw new IOException("worker CPU limit is unavailable");
            }
            final String membership = files.read(Path.of("/proc/self/cgroup")).strip();
            if (!membership.startsWith("0::/") || membership.contains("\n")) {
                throw new IOException("worker memory scope is unavailable");
            }
            final Path mount = Path.of("/sys/fs/cgroup");
            final Path group = mount.resolve(membership.substring(4)).normalize();
            if (!group.startsWith(mount)) {
                throw new IOException("worker memory scope is invalid");
            }
            final long memory = Long.parseLong(files.read(group.resolve("memory.max")).strip());
            final long swap = Long.parseLong(files.read(group.resolve("memory.swap.max")).strip());
            if (memory <= 0 || memory > MEMORY_BYTES || swap != 0) {
                throw new IOException("worker memory limit is ineffective");
            }
        } catch (NumberFormatException ex) {
            throw new IOException("worker limits are not finite");
        }
    }

    private static boolean cpuBound(String value) {
        final long seconds = Long.parseLong(value);
        return seconds > 0 && seconds <= CPU_SECONDS;
    }
}
