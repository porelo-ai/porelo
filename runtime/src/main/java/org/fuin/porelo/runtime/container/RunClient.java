package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * What a run's client leaves for whoever settles the run when the process waiting for it is gone,
 * and how its command is told from its client.
 *
 * @param exit The file it writes its exit code to as it ends, replaced whole.
 * @param started Told the client's process once it is started.
 * @param mayRun Asks whether the run's command may still run in the task; what cannot be read
 *     counts as running.
 */
public record RunClient(Path exit, Consumer<ProcessHandle> started, BooleanSupplier mayRun) {}
