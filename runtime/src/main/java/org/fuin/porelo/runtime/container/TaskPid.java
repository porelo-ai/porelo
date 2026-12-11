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
public record TaskPid(long pid, Instant started) {}
