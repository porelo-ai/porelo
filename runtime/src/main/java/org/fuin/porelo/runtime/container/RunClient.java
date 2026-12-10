package org.fuin.porelo.runtime.container;

import java.nio.file.Path;

/**
 * What a run's client leaves for whoever settles the run when the process waiting for it is gone.
 *
 * @param exit The file it writes its exit code to as it ends, replaced whole.
 * @param started Told the client's process once it is started.
 */
public record RunClient(Path exit, java.util.function.Consumer<ProcessHandle> started) {}
