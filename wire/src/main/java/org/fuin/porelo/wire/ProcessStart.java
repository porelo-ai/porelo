package org.fuin.porelo.wire;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * When a process started, in clock ticks since the machine's boot: what tells it from a later one
 * of the same id.
 *
 * <p>Never told by the clock. {@link ProcessHandle.Info#startInstant()} adds the ticks to the boot
 * time it read when this program started, and setting the clock moves that boot time: two programs
 * then read two starts for one process.
 */
public final class ProcessStart {

    /** Where the start stands after the command, which is in parentheses: field 22 of the file. */
    private static final int START = 19;

    private ProcessStart() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns when a process started.
     *
     * @param pid The process id.
     * @return The ticks, or empty when there is no such process or the system does not say.
     */
    public static Optional<Long> ticks(final long pid) {
        final String stat;
        // Through a stream: the file reports no size, which cuts it short in a native image.
        try (InputStream in = Files.newInputStream(Path.of("/proc", String.valueOf(pid), "stat"))) {
            stat = new String(in.readNBytes(4096), StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            return Optional.empty();
        }
        // The command may hold any character, so the last parenthesis ends it.
        final String[] fields = stat.substring(stat.lastIndexOf(')') + 1).strip().split("\\s+");
        return fields.length > START && fields[START].matches("[0-9]{1,18}")
                ? Optional.of(Long.valueOf(fields[START]))
                : Optional.empty();
    }
}
