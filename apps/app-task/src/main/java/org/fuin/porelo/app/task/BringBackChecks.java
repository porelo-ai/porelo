package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.Optional;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.wire.TaskProfile;
import org.fuin.porelo.wire.WhenSettled;
import org.jspecify.annotations.Nullable;

/**
 * Checks what a start asks of a task that exists already against how the task was made: what stays
 * as it was made, what its last run left, and whether its agent and its place are as recorded.
 * Nothing here brings the task back; the answer is a refusal, or {@code null} where none applies.
 */
final class BringBackChecks {

    private final PoreloContext context;

    private final BringBackPorts ports;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param ports What stays with the launch.
     */
    BringBackChecks(final PoreloContext context, final BringBackPorts ports) {
        this.context = context;
        this.ports = ports;
    }

    /**
     * Checks an existing task against what the start asks, in order, and refuses the first that
     * does not agree.
     *
     * @param request What to start.
     * @param reporter Where the refusals are said.
     * @param goingIn Whether the caller goes into a running task itself.
     * @param project The project the task belongs to.
     * @param container The task's container.
     * @param summary The container as the runtime lists it.
     * @return The answer that ends the bring-back, or {@code null} when every check passes.
     * @throws java.io.IOException When the task's reservation or record cannot be read or written.
     */
    @Nullable BringBackOutcome refusal(
            final LaunchRequest request,
            final LaunchReporter reporter,
            final boolean goingIn,
            final Project project,
            final String container,
            final org.fuin.porelo.runtime.ContainerSummary summary)
            throws java.io.IOException {
        final PrintWriter err = reporter.err();
        // Mounted when the task was made, with a reminder of its own: none is added or changed,
        // and the same one named again would read as if it could be.
        if (request.hostDirectory() != null) {
            throw new org.fuin.porelo.app.base.BadRequest("hostDirectory");
        }
        if (request.prompt() != null
                || ports.opening() != null
                || !goingIn && ports.continuesFromInbox(container)) {
            NoAgent.requireAgent(context, container);
        }
        if (request.shortName() != null) {
            final Optional<String> immutable =
                    TaskIdentities.shortNameRefusal(
                            new TaskIdentities(context).read(summary), request.shortName());
            if (immutable.isPresent()) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container + ": " + immutable.orElseThrow());
            }
        }
        ports.reserveTask(project, container, err);
        // Only now can no other task take its name: what its caller checked is looked at again.
        final CheckedTask checked = ports.again();
        if (checked != null && !checked.stands(context, project, container)) {
            return TaskBringBack.notTheCheckedOne(reporter, container, project.name());
        }
        // Refused by the launch: a stopped task needs 'ssh-keygen -Y' as a new one does. A running
        // one is only gone into, which needs no signature.
        if (!summary.running()
                && org.fuin.porelo.app.task.OpenSshFloor.ask(context.runner())
                        instanceof org.fuin.porelo.app.task.OpenSshFloor.TooOld) {
            return new BringBackOutcome.NotThere();
        }
        final String theirs = TaskInventory.ofAnotherProject(summary, project.name());
        if (theirs != null) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_OF_ANOTHER_PROJECT,
                    null,
                    theirs);
        }
        ports.startingBranch(TaskBase.recorded(context, container));
        // The parts it recorded stay, and a place given to a start that brings it back is its
        // run's, never dropped.
        final String moved = ports.broughtBackAt(project.name(), container);
        if (moved != null) {
            final TaskLaunch.PartsRefused partsRefused = ports.partsRefused();
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    partsRefused != null && partsRefused.rule() != null
                            ? StartRefusal.PARTS_BROKEN
                            : StartRefusal.RIGHTS_CHANGED,
                    null,
                    container + ": " + moved);
        }
        // Its branch at the forge was settled when it was created and recorded; one handed to a
        // start that brings it back would change nothing, and say nothing.
        if (request.branch() != null
                || request.fromLanded() != null
                || request.goesOnIn() != null
                || (request.base() != null && "FROM".equals(request.base().source()))) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with its branch, which stays as it was; start a new task"
                            + " for another branch");
        }
        // Fixed when it was created, as its agent was set up then, and handed to its agent again
        // from its record; a different number handed to a start that brings it back would change
        // nothing, and say nothing.
        final int kept = keptSubagents(container);
        if (request.subagents() != null && request.subagents() != kept) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with --subagents "
                            + kept
                            + ", which stays as it was; start it again without --subagents, or"
                            + " remove it and start a new task");
        }
        // A task's values were fixed when it was created, in its environment and its record; a
        // value handed to a start that brings it back would change neither, and said nothing.
        if (!request.parameters().isEmpty()) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with its values, which stay as they were; start it"
                            + " again without --set, --set-file and --set-env, or remove it and start"
                            + " a new task");
        }
        // Its files were written and mounted when it was made; a start that brings it back changes
        // none of them.
        if (!request.given().isEmpty()) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with the files it was given, which stay as they were;"
                            + " start it again without --given, or remove it and start a new task");
        }
        // Its box was mounted when it was made, under the name it was made with.
        if (request.result() != null) {
            final String keptResult = new TaskResult(context.paths()).name(container);
            if (!request.result().equals(keptResult)) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + (keptResult == null
                                        ? " was started without --result"
                                        : " was started with --result " + keptResult)
                                + ", which stays as it was; start it again without --result, or"
                                + " remove it and start a new task");
            }
        }
        if (request.stopOnExit() || request.endWithAgent()) {
            final TaskProfile profile = ports.keptProfile(container);
            if (profile == null
                    || (request.stopOnExit() && !profile.stopOnExit())
                    || (request.endWithAgent() && !profile.endWithAgent())) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + " keeps the session end choices it was started with; start it"
                                + " again without --stop-on-exit and --end-with-agent, or give a"
                                + " new task name");
            }
        }
        // Without --end-when-settled, --rm alone asks to remove what its start said to keep.
        final @Nullable WhenSettled settling = SettledWatch.choiceOf(context, container);
        if (request.endWhenSettled()
                ? settling != request.whenSettled()
                : settling == WhenSettled.STOP && !request.keep()) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + (settling == null
                                    ? " was started without --end-when-settled"
                                    : settling == WhenSettled.STOP
                                            ? " was started with --end-when-settled and without"
                                                    + " --rm"
                                            : " was started with --end-when-settled --rm")
                            + ", which stays as it was started; start it again without"
                            + " --end-when-settled and --rm, or give a new task name");
        }
        if (request.model() != null) {
            final TaskProfile profile = ports.keptProfile(container);
            if (profile != null && !request.model().equals(profile.model())) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + " was started with "
                                + (profile.model() == null
                                        ? "the agent's default model"
                                        : "model '" + profile.model() + "'")
                                + "; start it again without --model, or give a new task name to use"
                                + " another model");
            }
        }
        // Handed to its agent again from its record, which its agent, updated since, may no longer
        // take: refused before the task is brought back, since it keeps its effort.
        final String gone = recordedEffortGone(container);
        if (gone != null) {
            return TaskBringBack.refused(
                    reporter, container, project.name(), StartRefusal.EFFORT_GONE, null, gone);
        }
        // Handed to its agent again from its record, as its model is: another would change
        // nothing, and say nothing.
        if (request.effort() != null) {
            final TaskProfile profile = ports.keptProfile(container);
            if (profile != null && !request.effort().equals(profile.effort())) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + " was started with "
                                + (profile.effort() == null
                                        ? "no effort"
                                        : "effort '" + profile.effort() + "'")
                                + "; start it again without --effort, or give a new task name to"
                                + " use another effort");
            }
        }
        // Put into it when it was made, or into none: another named now would change nothing, and
        // say
        // nothing. A task whose record cannot be read is refused too, as it would be dropped.
        if (request.conversation() != null) {
            final TaskProfile profile = ports.keptProfile(container);
            final String keptIn = profile == null ? null : profile.conversation();
            if (!request.conversation().equals(keptIn)) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + (keptIn == null
                                        ? " was started in no conversation"
                                        : " was started in the conversation '" + keptIn + "'")
                                + ", which stays as it was; start it again without --conversation,"
                                + " or give a new task name to use another conversation");
            }
        }
        // A task's repository was fixed when it was created and cannot change, so a caller that
        // names a different one believes something false about work it is about to resume - and
        // would then look for that work where it is not. Ignoring it silently is the one answer
        // that leaves them believing it; the recorded one wins either way, so this says so rather
        // than acting on either.
        final String named;
        try {
            named =
                    request.repository() == null || request.repository().isBlank()
                            ? request.repository()
                            : GateSupport.repository(project, request.repository()).name();
        } catch (ProjectException ex) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.WRONG_USE,
                    null,
                    String.valueOf(ex.getMessage()));
        }
        if (request.online()) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.ONLINE_REFUSED,
                    null,
                    OnlineChoice.kept(container));
        }
        final String recorded = summary.repository();
        if (named != null
                && !named.isBlank()
                && recorded != null
                && !recorded.isBlank()
                && !named.equals(recorded)
                && !oneCheckout(project, named, recorded)) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " works on '"
                            + recorded
                            + "', not '"
                            + named
                            + "'. A task's repository is fixed when the task is created.");
        }
        final String otherKind = otherKind(request, container);
        if (otherKind != null) {
            return TaskBringBack.refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    otherKind);
        }

        return null;
    }

    /**
     * Makes the first changes to an existing task a start may bring back: records the place it
     * moved to and keeps what its last run left. Asked only once nothing else refuses the start.
     *
     * @param request What to start.
     * @param reporter Where the refusals are said.
     * @param goingIn Whether the caller goes into a running task itself.
     * @param project The project the task belongs to.
     * @param container The task's container.
     * @param summary The container as the runtime lists it.
     * @return The answer that ends the bring-back, or {@code null} when all is kept.
     * @throws java.io.IOException When the task's place cannot be written.
     */
    @Nullable BringBackOutcome kept(
            final LaunchRequest request,
            final LaunchReporter reporter,
            final boolean goingIn,
            final Project project,
            final String container,
            final org.fuin.porelo.runtime.ContainerSummary summary)
            throws java.io.IOException {
        ports.placeMoved(container);
        // Another start may have brought it up between the listing and the reservation.
        final boolean up =
                summary.running()
                        || context.containers().poreloTasks().stream()
                                .anyMatch(task -> task.name().equals(container) && task.running());
        if (up && !summary.running() && runsAgent(request, goingIn, container)) {
            return TaskBringBack.alreadyRunning(reporter, container, project.name());
        }
        if (!(up && goingIn && request.prompt() == null)) {
            // Its last run's record, session and result, which this start replaces.
            final RunSettling.Before before;
            try {
                before = RunSettling.of(context).keepBeforeStart(container, up);
            } catch (java.io.IOException ex) {
                return notKept(reporter, container, project.name(), ex);
            }
            if (before == RunSettling.Before.TOO_SOON) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.LAST_RUN_JUST_ENDED,
                        null,
                        justEnded(container));
            }
            if (!up) {
                // Nothing writes it any more. In a task that is up its run may still work.
                try {
                    new TaskResult(context.paths()).keepBeforeAgent(container);
                } catch (final TaskResult.NotKept ex) {
                    return resultNotKept(reporter, container, project.name(), ex);
                }
            }
        }
        return null;
    }

    /**
     * Refuses a start that runs the agent of a task that is up while how its last run ended cannot
     * be read yet. Changes nothing: a run that ended since the start looked is kept by {@link
     * #keepEnded}, once the credential its agent needs was asked about.
     *
     * @param reporter Where the refusal is said.
     * @param project The project the task belongs to.
     * @param container The task's container.
     * @return The refusal, or {@code null} when there is none.
     */
    @Nullable BringBackOutcome tooSoon(
            final LaunchReporter reporter, final Project project, final String container) {
        try {
            return RunSettling.of(context).tooSoon(container)
                    ? TaskBringBack.refused(
                            reporter,
                            container,
                            project.name(),
                            StartRefusal.LAST_RUN_JUST_ENDED,
                            null,
                            justEnded(container))
                    : null;
        } catch (final java.io.IOException ex) {
            return notKept(reporter, container, project.name(), ex);
        }
    }

    /**
     * Keeps what the last run of a task that is up left, before a run in it takes its place.
     *
     * @param container The task, whose run was read as ended.
     * @return The refusal, or {@code null} when it is kept.
     */
    @Nullable BringBackOutcome keepEnded(
            final LaunchReporter reporter, final Project project, final String container) {
        try {
            if (RunSettling.of(context).keepEnded(container) == RunSettling.Before.TOO_SOON) {
                return TaskBringBack.refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.LAST_RUN_JUST_ENDED,
                        null,
                        justEnded(container));
            }
            new TaskResult(context.paths()).keepBeforeAgent(container);
            return null;
        } catch (final TaskResult.NotKept ex) {
            return resultNotKept(reporter, container, project.name(), ex);
        } catch (final java.io.IOException ex) {
            return notKept(reporter, container, project.name(), ex);
        }
    }

    /** Whether this start runs the task's agent with nobody attached. */
    boolean runsAgent(final LaunchRequest request, final boolean goingIn, final String container) {
        return request.prompt() != null || !goingIn && ports.continuesFromInbox(container);
    }

    /** Says that how the last run ended cannot be read yet. */
    static String justEnded(final String container) {
        return "the last run of "
                + container
                + " ended just now and how cannot be read yet; start it again in about ten"
                + " seconds";
    }

    private static BringBackOutcome notKept(
            final LaunchReporter reporter,
            final String container,
            final String project,
            final java.io.IOException cause) {
        return TaskBringBack.refused(
                reporter,
                container,
                project,
                StartRefusal.LAST_RUN_NOT_KEPT,
                null,
                "what the last run of "
                        + container
                        + " left could not be kept, so it was not started: "
                        + cause.getMessage());
    }

    private static BringBackOutcome resultNotKept(
            final LaunchReporter reporter,
            final String container,
            final String project,
            final TaskResult.NotKept cause) {
        return TaskBringBack.refused(
                reporter,
                container,
                project,
                StartRefusal.LAST_RUN_NOT_KEPT,
                null,
                cause.refused(container));
    }

    /**
     * Says why an existing task cannot be brought back as this start asks, when it was made the
     * other kind: one that reads its whole project, or one with a gate on one repository.
     *
     * <p>Its kind was fixed when it was made, by what its container mounts: a gated task brought
     * back for reading would still hold its gate, its token and its certificate, and a reading task
     * brought back for one repository still has none of them. Read from the directory of what it
     * reads, which is there from before its container until its removal.
     *
     * @param container The existing task.
     * @return The refusal, a usage error, or {@code null} when the start asks for its own kind.
     */
    private @Nullable String otherKind(final LaunchRequest request, final String container) {
        if (request.checkout() != null) {
            return container
                    + " is there already and keeps the repositories it was made with; start it again"
                    + " without --source and --checkout, or start a new task under another name";
        }
        final TaskRepositories made = new TaskRepositories(context.paths(), container);
        final boolean reads = made.exists();
        if (request.reads() && !reads) {
            final String option = request.readOnly() ? "--read-only" : "--all-repositories";
            return container
                    + " was made to work on one repository and stays so; start a new task with "
                    + option
                    + " under another name to "
                    + (request.readOnly() ? "read its repository" : "read every repository");
        }
        if (made.single()) {
            // Made read only on its repository: named again, or by its name alone, it comes back.
            if (request.allRepositories() || request.noGate()) {
                return container
                        + " was made to read one repository and stays so; start it again without "
                        + (request.noGate() ? "--no-gate" : "--all-repositories")
                        + ", or start a new task under another name";
            }
            return null;
        }
        if (reads && request.readOnly()) {
            return container
                    + " was made to read every repository and stays so; start it again without"
                    + " --read-only, or start a new task under another name";
        }
        final boolean namesOne =
                request.repository() != null && !request.repository().isBlank() || request.noGate();
        if (reads && namesOne) {
            return container
                    + " was made to read every repository and stays so; start it again without "
                    + (request.noGate() ? "--no-gate" : "--repository")
                    + ", or start a new task under another name";
        }
        return null;
    }

    /**
     * Returns the number of subagents a task's start settled, as its record keeps it.
     *
     * @param container The task's container.
     * @return The number; 0 for a task whose record does not say, which is what it was told.
     */
    private int keptSubagents(final String container) {
        final TaskProfile profile = ports.keptProfile(container);
        return profile == null ? 0 : profile.subagents();
    }

    /**
     * Says why a task's recorded effort cannot be handed to its agent as installed now, if it
     * cannot.
     *
     * @param container The task's container.
     * @return The refusal, or {@code null} when it has none, the agent still takes it, or the agent
     *     is not installed (refused where that is).
     */
    private @Nullable String recordedEffortGone(final String container) {
        final TaskProfile profile = ports.keptProfile(container);
        if (profile == null || profile.effort() == null || profile.agent() == null) {
            return null;
        }
        try (InstalledAgents agents = ports.installedAgents().get()) {
            final InstalledAgent agent = agents.find(profile.agent()).orElse(null);
            return agent == null
                    ? null
                    : TaskSession.effortGone(container, agent.definition(), profile.effort());
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            // An agent that cannot be asked is refused where it is started, in its own words.
            return null;
        }
    }

    /**
     * Tells whether two repositories of {@code default} are one checkout's: the one its guarded
     * tasks work on and one its online tasks do. A start names the checkout, and the task goes on
     * on the one it recorded.
     */
    private boolean oneCheckout(final Project project, final String named, final String recorded) {
        if (!DefaultProject.is(project.name())) {
            return false;
        }
        final String checkout = checkoutOf(named);
        return !checkout.isEmpty() && RepositoryAddress.same(checkout, checkoutOf(recorded));
    }

    private String checkoutOf(final String repository) {
        return new DefaultProject(context)
                .usableEntries().stream()
                        .filter(entry -> entry.name().equals(repository))
                        .map(DefaultProject.Entry::checkout)
                        .findFirst()
                        .orElse("");
    }
}
