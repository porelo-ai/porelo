package org.fuin.porelo.daemon;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The task area's registrar: it registers each function of a task by its own class, the core's in
 * {@link TaskLifecycleMethods}, {@link TaskStartMethods} and {@link TaskLogMethods}, and {@link
 * TaskHistoryMethods}, {@link TaskReportsMethods}, {@link TaskFilesMethods}, {@link
 * TaskCertificatesMethods} and {@link TaskCareMethods}, so a change to one function is a change to
 * its own file; {@link PoreloDaemon} only says which areas there are. The person's socket and a
 * task's own register through it alike.
 */
final class TaskMethods {

    private TaskMethods() {}

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @return What the start shares with the other functions of a task on this server.
     */
    static TaskStartMethods.Shared register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep) {
        return register(
                server,
                context,
                inventory,
                control,
                signIns,
                sweep,
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                null);
    }

    /**
     * Registers this area's methods; the person's server also brings back what a restart of the
     * host interrupted.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     * @param bringingBack The person, on the person's server, which brings their tasks back once
     *     for the daemon; {@code null} on a task's own socket, which never does.
     * @return What the start shares with the other functions of a task on this server.
     */
    static TaskStartMethods.Shared register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            org.fuin.porelo.wire.varlink.Caller.@org.jspecify.annotations.Nullable Owner
                    bringingBack) {
        TaskHistoryMethods.register(server, context, sweep);
        TaskLifecycleMethods.register(server, context, inventory, control, reviews);
        TaskReportsMethods.register(server, context);
        TaskLogMethods.register(server, context);
        TaskFilesMethods.register(server, context);
        final TaskStartMethods.Shared started =
                TaskStartMethods.register(server, context, signIns, reviews, sweep, bringingBack);
        // The start's waits, which Certify answers, and its pass after a restart's lift.
        TaskCertificatesMethods.register(server, context, started.certificates());
        TaskCareMethods.register(server, context, control, started.afterLift());
        return started;
    }
}
