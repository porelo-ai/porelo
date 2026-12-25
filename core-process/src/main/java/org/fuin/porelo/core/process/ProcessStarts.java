package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * When a process started, as a record that outlives a boot keeps it: the machine's boot id and the
 * clock ticks since that boot, {@code <boot id>/<ticks>}. With the process id it names one process,
 * whatever the clock was set to since. The ticks alone would repeat from boot to boot.
 */
public final class ProcessStarts {

    private static final Pattern RECORDED = Pattern.compile("([0-9a-f-]{36})/([0-9]{1,18})");

    private final LinuxProcesses.Reader reader;

    /** Reads this machine's process files. */
    public ProcessStarts() {
        this(LinuxProcesses::read);
    }

    /**
     * Uses the given reader.
     *
     * @param reader Reads one process file; tests give fixed answers or failures.
     */
    public ProcessStarts(final LinuxProcesses.Reader reader) {
        this.reader = reader;
    }

    /**
     * Returns when a running process started, for a record.
     *
     * @param pid The process id.
     * @return The start.
     * @throws IOException When the process has ended, or its start or the boot id cannot be read: a
     *     record without them could not be told from another process's.
     */
    public String of(final long pid) throws IOException {
        return new MachineBoots(reader).id() + "/" + LinuxProcesses.startTicks(stat(pid), pid);
    }

    /**
     * Returns when this process started, for a record.
     *
     * @return The start.
     * @throws IOException When it cannot be read.
     */
    public String own() throws IOException {
        return of(ProcessHandle.current().pid());
    }

    /**
     * Says whether the process a record names may still run. What cannot be read counts as running,
     * so that nothing a living process holds is given to another.
     *
     * @param pid The process id the record names.
     * @param recorded The start it names, as {@link #of} gave it.
     * @return {@code false} only when the process is known to be gone.
     */
    public boolean holds(final long pid, final String recorded) {
        if (pid < 1) {
            return false;
        }
        final String stat;
        try {
            stat = stat(pid);
        } catch (NoSuchFileException gone) {
            return false;
        } catch (IOException unreadable) {
            // A process that ends while it is read fails otherwise than one that never was.
            return ProcessHandle.of(pid).isPresent();
        }
        if (stat.substring(stat.lastIndexOf(')') + 1).strip().matches("(?s)[ZXx]\\b.*")) {
            return false;
        }
        final Matcher start = RECORDED.matcher(recorded);
        if (!start.matches()) {
            // A start in another form is no living process's of today: only a missing one says
            // nothing.
            return recorded.isBlank();
        }
        try {
            if (!new MachineBoots(reader).id().equals(start.group(1))) {
                return false;
            }
            return LinuxProcesses.startTicks(stat, pid) == Long.parseLong(start.group(2));
        } catch (IOException unreadable) {
            return true;
        }
    }

    private String stat(final long pid) throws IOException {
        return reader.read(Path.of("/proc/" + pid + "/stat"));
    }
}
