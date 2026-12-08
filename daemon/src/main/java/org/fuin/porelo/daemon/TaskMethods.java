package org.fuin.porelo.daemon;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The task area's registrar: it registers the area's methods by delegating to {@link
 * TaskLifecycleMethods}, {@link TaskLogMethods}, {@link TaskUploadMethods} and {@link
 * TaskStartMethods}, one class per concern, so a change to one concern is a change to its own file;
 * {@link PoreloDaemon} only says which areas there are.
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
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep) {
        register(
                server,
                context,
                inventory,
                control,
                signIns,
                sweep,
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()));
    }

    /**
     * Registers this area's methods, a start at a pull request and a task's end going through the
     * daemon's one run record.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews) {
        register(server, context, inventory, control, signIns, sweep, reviews, false);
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
     * @param bringingBack Whether this is the person's server, which brings tasks back once for the
     *     daemon; a task's own socket never does.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            boolean bringingBack) {
        TaskLifecycleMethods.register(server, context, inventory, control, sweep, reviews);
        TaskLogMethods.register(server, context);
        TaskUploadMethods.register(server, context);
        TaskStartMethods.register(server, context, signIns, reviews, sweep, bringingBack);
    }
}
