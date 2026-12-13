package org.fuin.porelo.core.feature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** What {@code /proc} says of a process: whether it runs, since when, and as whom it acts. */
public final class Processes {

    private Processes() {}

    /**
     * A running process's start time in clock ticks, field 22 of its {@code stat}; with its pid it
     * names the process even after the pid is reused.
     *
     * @param proc Where {@code /proc} is.
     * @param pid The process.
     * @return Its start time, or empty when it is gone, a zombie, or its {@code stat} is not read.
     */
    public static Optional<Long> start(Path proc, long pid) {
        final String stat;
        try {
            stat =
                    Files.readString(
                            proc.resolve(Long.toString(pid)).resolve("stat"),
                            StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return Optional.empty();
        }
        // The program name in field 2 may hold spaces and parentheses; the fields after it do not.
        final int name = stat.lastIndexOf(')');
        if (name < 0 || name + 2 > stat.length()) return Optional.empty();
        final String[] after = stat.substring(name + 2).trim().split(" ");
        // Field 3 is after[0], the state; field 22 is after[19].
        if (after.length < 20 || "Z".equals(after[0]) || "X".equals(after[0]))
            return Optional.empty();
        try {
            return Optional.of(Long.parseLong(after[19]));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /** Whether the process with that pid is still the one that started at that time. */
    public static boolean running(long pid, long start) {
        return start(Path.of("/proc"), pid).filter(found -> found == start).isPresent();
    }

    /**
     * Whether this process acts as root: its effective uid, the second field of {@code Uid:} in
     * {@code /proc/self/status}.
     */
    public static boolean root() {
        try {
            for (final String line :
                    Files.readAllLines(Path.of("/proc/self/status"), StandardCharsets.US_ASCII))
                if (line.startsWith("Uid:")) {
                    final String[] ids = line.substring(4).trim().split("\\s+");
                    return ids.length > 1 && "0".equals(ids[1]);
                }
        } catch (IOException ex) {
            return false;
        }
        return false;
    }
}
