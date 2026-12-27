package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.jspecify.annotations.Nullable;

/** A start's choice of online, judged alike at the command line, by the daemon and by its check. */
public final class OnlineChoice {

    private OnlineChoice() {}

    /**
     * Refuses the choice beside an option that leaves no gate to pass work on, or that names
     * another address than the one the start says.
     *
     * @param noGate Whether the task has no gate.
     * @param readOnly Whether it reads one repository.
     * @param allRepositories Whether it reads every repository.
     * @param upstream The upstream given, or {@code null}.
     * @param newCheckout Whether a checkout is made for it.
     * @throws OnlineStart.Refused Naming the options.
     */
    static void refuseBeside(
            final boolean noGate,
            final boolean readOnly,
            final boolean allRepositories,
            final @Nullable String upstream,
            final boolean newCheckout) {
        final List<String> named = new ArrayList<>();
        if (noGate) {
            named.add("--no-gate");
        }
        if (readOnly) {
            named.add("--read-only");
        }
        if (allRepositories) {
            named.add("--all-repositories");
        }
        if (upstream != null) {
            named.add("--upstream");
        }
        if (newCheckout) {
            named.add("--source");
        }
        if (!named.isEmpty()) {
            throw new OnlineStart.Refused(
                    "--online passes the task's pushes on to the central forge, so it takes no "
                            + String.join(", ", named));
        }
    }

    /**
     * Refuses the choice beside a task that is there, or whose records do not say.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param task The task's name, or {@code null} for a start that names none.
     * @throws OnlineStart.Refused When it is there.
     */
    static void refuseExisting(
            final PoreloContext context, final String project, final @Nullable String task) {
        if (task == null || task.isBlank()) {
            return;
        }
        if (!(new TaskIdentities(context).lookup(task, project)
                        instanceof TaskIdentities.Refused refused)
                || refused.reason() != TaskIdentities.Reason.MISSING) {
            throw new OnlineStart.Refused(kept(task));
        }
    }

    /**
     * Says why a task that is there does not become online.
     *
     * @param task The task or its container.
     * @return The refusal.
     */
    static String kept(final String task) {
        return task
                + " is there already and keeps the class it was started with; start it again"
                + " without --online, or start a new task under another name";
    }

    /**
     * Settles an online start, says its address and only then makes its entry.
     *
     * @param context The machine.
     * @param request The start; its repository is named.
     * @param rights The rights the start names, or {@code null}.
     * @param notices Where the address is said.
     * @return The machine and repository to launch on, or {@code null} for a request the launch
     *     refuses by itself, before it makes anything.
     * @throws org.fuin.porelo.core.project.ProjectException When it cannot be online, or as {@link
     *     StartNeeds.Missing} when the person's key or credential is missing.
     */
    public static OnlineStart.@Nullable Made settled(
            final PoreloContext context,
            final LaunchRequest request,
            final java.util.@Nullable Set<org.fuin.porelo.gate.review.Right> rights,
            final StartNotices notices) {
        if (request.goesOnInRefusal() != null
                || request.landedRefusal() != null
                || request.resultRefusal() != null
                || request.givenRefusal() != null
                || request.sessionEndRefusal() != null) {
            return null;
        }
        refuseBeside(
                request.noGate(),
                request.readOnly(),
                request.allRepositories(),
                request.upstream(),
                request.checkout() != null || !request.sources().isEmpty());
        final String project = context.projectReader().read(request.projectFile()).name();
        final OnlineStart start = OnlineStart.of(context, project, request.repository());
        refuseExisting(context, project, request.task());
        StartNeeds.of(context).refuseOnline(start.address());
        LaunchStep.say(
                notices,
                start.said(
                        rights == null || rights.contains(org.fuin.porelo.gate.review.Right.PUSH)));
        return start.made();
    }
}
