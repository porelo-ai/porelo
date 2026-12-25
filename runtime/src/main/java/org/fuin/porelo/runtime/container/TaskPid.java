package org.fuin.porelo.runtime.container;

/**
 * A running container's init process, as the host sees it: its process id and when that process
 * started. The two together name one process; a process id alone may be reused once the container
 * ended.
 *
 * @param pid Host process id of the container's init process.
 * @param started When that process started, in clock ticks since the machine's boot: setting the
 *     clock changes how two programs tell the same start by the clock, never this.
 */
public record TaskPid(long pid, long started) {

    /**
     * Formats the start for a helper's {@code --pid-started} option.
     *
     * @return The ticks.
     */
    public String format() {
        return Long.toString(started);
    }

    /**
     * Reads the identity a starter passed to a helper, without asking the process again.
     *
     * @param pid The process id passed beside the start.
     * @param started The value of {@code --pid-started}.
     * @return The identity the starter found.
     * @throws NumberFormatException If the start is no number of ticks.
     */
    public static TaskPid parse(final long pid, final String started) {
        return new TaskPid(pid, Long.parseLong(started));
    }
}
