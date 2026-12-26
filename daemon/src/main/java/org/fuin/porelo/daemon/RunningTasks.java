package org.fuin.porelo.daemon;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.taskfiles.NotRunning;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.project.ContainerName;

/** Tells whether a task a call names is one of Porelo's and running. */
final class RunningTasks {

    private RunningTasks() {}

    /**
     * Returns a task's name when it is one of Porelo's and running.
     *
     * @param context The machine.
     * @param task The name a caller gave.
     * @return The same name.
     * @throws ContractException NoSuchTask, or NotRunning.
     */
    static String runningTask(final PoreloContext context, final String task) {
        final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> found =
                ContainerName.isTask(task)
                        ? context.containers().poreloTasks().stream()
                                .filter(each -> each.name().equals(task))
                                .findFirst()
                        : java.util.Optional.empty();
        if (found.isEmpty()) {
            throw new NoSuchTask(task);
        }
        if (!found.get().running()) {
            throw new NotRunning(task);
        }
        return task;
    }
}
