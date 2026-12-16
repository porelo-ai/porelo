package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * Reads which boot of the machine this is: the one place the kernel's boot id is read.
 *
 * <p>The boot id alone does not tell every restart apart: a WSL distribution can be shut down and
 * started again while the kernel, and so its boot id, stays. The start of PID 1 does, so a boot is
 * both; where PID 1 is hidden from this account, the boot id alone.
 */
public final class MachineBoots {

    private static final Path BOOT_ID = Path.of("/proc/sys/kernel/random/boot_id");

    private static final Path INIT_STAT = Path.of("/proc/1/stat");

    private static final Path STAT = Path.of("/proc/stat");

    private static final String UUID = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    private final LinuxProcesses.Reader reader;

    /**
     * One boot of the machine.
     *
     * @param id The kernel's boot id.
     * @param initStart When PID 1 started, in clock ticks since the kernel's boot, or {@code null}
     *     where PID 1 is hidden.
     */
    public record Boot(String id, @Nullable Long initStart) {
        /** Refuses an id the kernel cannot have given. */
        public Boot {
            if (!id.matches(UUID)) {
                throw new IllegalArgumentException("the machine boot identity is malformed");
            }
            if (initStart != null && initStart < 0) {
                throw new IllegalArgumentException("the start of PID 1 is malformed");
            }
        }
    }

    /** Reads this machine's files, in native images too. */
    public MachineBoots() {
        this(LinuxProcesses::read);
    }

    /**
     * Uses the given reader.
     *
     * @param reader Reads one process file; tests give fixed answers or failures.
     */
    public MachineBoots(final LinuxProcesses.Reader reader) {
        this.reader = reader;
    }

    /**
     * Returns the kernel's boot id.
     *
     * @return The id.
     * @throws IOException When it cannot be read or is malformed.
     */
    public String id() throws IOException {
        final String id = reader.read(BOOT_ID).strip();
        if (!id.matches(UUID)) {
            throw new IOException("the machine boot identity is malformed");
        }
        return id;
    }

    /**
     * Returns the boot the machine is in: its id and, where it can be read, the start of PID 1.
     *
     * @return The boot.
     * @throws IOException When the boot id cannot be read.
     */
    public Boot current() throws IOException {
        final String id = id();
        Long init;
        try {
            init = LinuxProcesses.startTicks(reader.read(INIT_STAT), 1);
        } catch (IOException ex) {
            // Hidden from this account, as a hardened /proc does: the boot id alone.
            init = null;
        }
        return new Boot(id, init);
    }

    /**
     * Returns when the kernel booted, from its own count.
     *
     * <p>Read once per process by its callers: the kernel keeps the boot as seconds since the epoch
     * by the clock at the moment it is asked, so it moves when the clock is set.
     *
     * @return The moment, or {@code null} when it cannot be read.
     */
    public @Nullable Instant bootedAt() {
        try {
            for (final String line : reader.read(STAT).split("\n")) {
                if (line.startsWith("btime ")) {
                    return Instant.ofEpochSecond(Long.parseLong(line.substring(6).strip()));
                }
            }
        } catch (IOException | NumberFormatException ex) {
            return null;
        }
        return null;
    }
}
