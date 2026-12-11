package org.fuin.porelo.runtime.container;

import java.time.Instant;

/**
 * A running container's init process, as the host sees it: its process id and the instant that
 * process started. The two together name one process; a process id alone may be reused once the
 * container ended.
 *
 * @param pid Host process id of the container's init process.
 * @param started When that process started.
 */
public record TaskPid(long pid, Instant started) {

    /**
     * Formats the start instant for a helper's {@code --pid-started} option without losing
     * precision.
     *
     * @return The start instant in ISO-8601 form.
     */
    public String format() {
        return started.toString();
    }

    /**
     * Reads the identity a starter passed to a helper, without asking the process again.
     *
     * @param pid The process id passed beside the start instant.
     * @param started The value of {@code --pid-started}.
     * @return The identity the starter found.
     * @throws java.time.format.DateTimeParseException If the instant cannot be read.
     */
    public static TaskPid parse(final long pid, final String started) {
        return new TaskPid(pid, Instant.parse(started));
    }
}
