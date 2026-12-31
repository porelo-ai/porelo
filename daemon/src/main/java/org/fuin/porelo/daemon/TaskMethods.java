package org.fuin.porelo.daemon;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;

/**
 * The task area's registrar: it adds each contract of a task by its own class, the core's in {@link
 * TaskControlMethods}, and {@link TaskHistoryMethods}, {@link TaskReportsMethods}, {@link
 * TaskFilesMethods}, {@link TaskCertificatesMethods} and {@link TaskCareMethods}, so a change to
 * one function is a change to its own file; {@link PoreloDaemon} only says which areas there are.
 * The person's socket and a task's own register through it alike.
 */
final class TaskMethods {

    private TaskMethods() {}

    /**
     * Registers this area's methods.
     *
     * @param contracts The socket's contracts.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param listings What answers the projects and the agents.
     * @return What the start shares with the other functions of a task on this server.
     */
    static TaskStartMethods.Shared add(
            DaemonContracts contracts,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            TaskListings listings) {
        return add(
                contracts,
                context,
                inventory,
                control,
                signIns,
                sweep,
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                null,
                listings);
    }

    /**
     * Registers this area's methods; the person's server also brings back what a restart of the
     * host interrupted.
     *
     * @param contracts The socket's contracts.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     * @param bringingBack The person, on the person's server, which brings their tasks back once
     *     for the daemon; {@code null} on a task's own socket, which never does.
     * @param listings What answers the projects and the agents.
     * @return What the start shares with the other functions of a task on this server.
     */
    static TaskStartMethods.Shared add(
            DaemonContracts contracts,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            org.fuin.porelo.contracts.http.Caller.@org.jspecify.annotations.Nullable Owner
                    bringingBack,
            TaskListings listings) {
        final TaskStartMethods.Shared started =
                TaskStartMethods.shared(context, signIns, reviews, sweep, bringingBack);
        final TaskStartMethods.Starting starting =
                (request, told, answers, caller) ->
                        TaskStart.answer(
                                context,
                                signIns,
                                reviews,
                                started.certificates(),
                                request,
                                told,
                                answers,
                                caller,
                                () -> {});
        TaskControlMethods.add(
                contracts,
                new TaskControlMethods(
                        new TaskControlMethods.Parts(
                                context,
                                inventory,
                                control,
                                reviews,
                                listings,
                                Offers.Kept.of(context),
                                contracts,
                                new CheckoutReviewMethods(
                                        CheckoutReviewMethods.Parts.of(context, starting))),
                        starting));
        final org.fuin.porelo.app.task.TaskDownloads downloads =
                new org.fuin.porelo.app.task.TaskDownloads(
                        org.fuin.porelo.app.task.TaskDownloads.Parts.of(context));
        if (bringingBack != null) {
            // Only the person takes files out, so only their server lets the copies go.
            sweep.add(downloads::sweep);
        }
        TaskFilesMethods.add(contracts, new TaskFilesMethods(context, downloads));
        TaskReportsMethods.add(contracts, new TaskReportsMethods(context));
        TaskHistoryMethods.add(contracts, new TaskHistoryMethods(context, sweep));
        // The start's waits, which Certify answers, and its pass after a restart's lift.
        TaskCertificatesMethods.add(
                contracts, new TaskCertificatesMethods(context, started.certificates()));
        TaskCareMethods.add(contracts, new TaskCareMethods(context, control, started.afterLift()));
        return started;
    }
}
