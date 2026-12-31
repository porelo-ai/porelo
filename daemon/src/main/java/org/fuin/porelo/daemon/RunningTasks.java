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
        if (!runs(context, task)) {
            throw new NotRunning(task);
        }
        return task;
    }

    /**
     * Tells whether a task, which may be stopped, runs.
     *
     * @param context The machine.
     * @param task The name a caller gave.
     * @return Whether it does.
     * @throws ContractException NoSuchTask when it is none of Porelo's.
     */
    static boolean runs(final PoreloContext context, final String task) {
        if (!ContainerName.isTask(task)) {
            throw new NoSuchTask(task);
        }
        return context.containers().poreloTasks().stream()
                .filter(each -> each.name().equals(task))
                .findFirst()
                .orElseThrow(() -> new NoSuchTask(task))
                .running();
    }
}
