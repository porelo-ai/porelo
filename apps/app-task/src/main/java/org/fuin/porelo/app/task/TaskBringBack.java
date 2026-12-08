package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskHelpers;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.base.TaskRepositories;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.base.TaskResult;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * Brings back a task that already exists, or says it is running, and says what it does as notices.
 *
 * <p>Its answer is a {@link BringBackOutcome}: one case for each way bringing a task back ends. A
 * refusal is said once, in the words of {@link StartLines}, and answered with its {@link
 * StartRefusal}; a caller needs no text to know why. A question for the person, where one is asked,
 * stays with the command.
 */
final class TaskBringBack {

    private final LaunchParts parts;

    private final PoreloContext context;

    private final BringBackPorts ports;

    /** Says whether the agent of a task whose container is up has ended its run. */
    private final java.util.function.Predicate<String> runEnded;

    /** What to start; replaced once, when a container name given as the task is taken apart. */
    private LaunchRequest request;

    /**
     * Creates the bring-back of a task.
     *
     * @param parts The ports the start's request check and project read need.
     * @param context The machine.
     * @param request What to start.
     * @param ports What stays with the launch.
     */
    TaskBringBack(
            final LaunchParts parts,
            final PoreloContext context,
            final LaunchRequest request,
            final BringBackPorts ports) {
        this(parts, context, request, ports, null);
    }

    /**
     * Creates the bring-back of a task, reading whether its run ended through another check.
     *
     * @param parts The ports the start's request check and project read need.
     * @param context The machine.
     * @param request What to start.
     * @param ports What stays with the launch.
     * @param runEnded Says whether the agent of a task whose container is up has ended its run;
     *     {@code null} for the reading of the machine itself.
     */
    TaskBringBack(
            final LaunchParts parts,
            final PoreloContext context,
            final LaunchRequest request,
            final BringBackPorts ports,
            final java.util.function.@Nullable Predicate<String> runEnded) {
        this.parts = parts;
        this.context = context;
        this.request = request;
        this.ports = ports;
        this.runEnded = runEnded == null ? this::runEndedOnMachine : runEnded;
    }

    /**
     * Brings an existing task back, or says it is running.
     *
     * @param notices Where progress, warnings and refusals go, as they happen.
     * @param goingIn Whether the caller goes into a running task itself, as a person's start at a
     *     terminal does: then a running task is answered with code 0 and {@code RUNNING}, and
     *     nothing is said of it here.
     * @return What happened; {@link BringBackOutcome.NotThere} when there is nothing to bring back
     *     and the task has to be created.
     */
    BringBackOutcome bringBack(final StartNotices notices, final boolean goingIn) {
        ports.credentialRefusal(null);
        if (ports.certifiedAhead()) {
            // The key names the task: one drawn is always a new task, never one brought back.
            return new BringBackOutcome.NotThere();
        }
        final NoticeWriter out = NoticeWriter.of(notices, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(notices, Notice.Stream.ERR);
        final LaunchReporter reporter = new LaunchReporter(notices, out, err);
        boolean heldForRun = false;
        try {
            final BringBackOutcome found = steps(reporter, goingIn);
            // A run to begin again keeps the task's reservation until it has begun, so a second
            // start in between is refused rather than finding the run ended too and running a
            // second agent beside it. Not for an opening text, which the daemon refuses unrun.
            heldForRun = found instanceof BringBackOutcome.Rerun && ports.opening() == null;
            return found;
        } catch (TaskReservations.ContainerNameTaken ex) {
            ports.nameTaken(ex);
            reporter.say(StartRefusal.NAME_TAKEN, false, String.valueOf(ex.getMessage()));
            return new BringBackOutcome.Refused(
                    ex.container, ex.project, StartRefusal.NAME_TAKEN, null);
        } catch (final TaskReservations.LeftoverNotDeleted ex) {
            reporter.say(StartRefusal.LEFTOVER_NOT_DELETED, false, ex.detail());
            return new BringBackOutcome.Refused("", "", StartRefusal.LEFTOVER_NOT_DELETED, null);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            ports.credentialRefusal(new TaskLaunch.CredentialRefusal("", true, null));
            reporter.say(ports.reservationVaultRefusal(), true, String.valueOf(ex.getMessage()));
            return new BringBackOutcome.Refused("", "", ports.reservationVaultRefusal(), null);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } finally {
            if (!heldForRun) {
                ports.releaseReservation();
            }
        }
    }

    /**
     * Refuses bringing a task back: says why once, in the words of {@link StartLines}, and answers
     * with the reason, whose exit code the answer carries; {@code action} is the word the contract
     * calls the refusal by, or {@code null} for one it names none for.
     */
    private static BringBackOutcome.Refused refused(
            final LaunchReporter reporter,
            final String container,
            final String project,
            final StartRefusal reason,
            final @Nullable String action,
            final String... detail) {
        reporter.say(reason, false, detail);
        return new BringBackOutcome.Refused(container, project, reason, action);
    }

    private BringBackOutcome steps(final LaunchReporter reporter, final boolean goingIn)
            throws java.io.IOException {
        final PrintWriter out = reporter.out();
        final PrintWriter err = reporter.err();

        if (request.dryRun()
                || request.allRepositoriesRefusal() != null
                || request.readOnlyRefusal() != null
                || request.resultRefusal() != null
                || request.givenRefusal() != null
                || request.sessionEndRefusal() != null) {
            // A dry run must touch nothing, and asking the runtime what exists is touching it. The
            // launch says what it would do; the listing's startAction says which case applies.
            // A start refused for what it asks is refused by the launch, before it touches
            // anything.
            return new BringBackOutcome.NotThere();
        }
        final Project project;
        try {
            project = ProjectReader.read(request.projectFile());
        } catch (RuntimeException ex) {
            // Not this method's refusal to make: the launch reads the same file and says what is
            // wrong with it far better than a guess here would.
            return new BringBackOutcome.NotThere();
        }

        request = ports.adopt(project, reporter.notices());
        final String container = ports.startContainer(project);
        final Optional<org.fuin.porelo.runtime.ContainerSummary> summary =
                context.podman().poreloTasks().stream()
                        .filter(found -> found.name().equals(container))
                        .findFirst();
        if (summary.isEmpty()) {
            if (parts.newTaskRefusal().apply(project.name(), request.task()).isEmpty()) {
                new TaskReservations(context).checkClaim(project.name(), request.task(), container);
            }
            return new BringBackOutcome.NotThere();
        }
        if (request.prompt() != null
                || ports.opening() != null
                || !goingIn && ports.continuesFromInbox(container)) {
            NoAgent.requireAgent(context, container);
        }
        if (request.shortName() != null) {
            final Optional<String> immutable =
                    TaskIdentities.shortNameRefusal(
                            new TaskIdentities(context).read(summary.get()), request.shortName());
            if (immutable.isPresent()) {
                return refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container + ": " + immutable.orElseThrow());
            }
        }
        ports.reserveTask(project, container, err);
        // Refused by the launch: a stopped task needs 'ssh-keygen -Y' as a new one does. A running
        // one is only gone into, which needs no signature.
        if (!summary.get().running()
                && org.fuin.porelo.app.base.OpenSshFloor.ask(context.runner())
                        instanceof org.fuin.porelo.app.base.OpenSshFloor.TooOld) {
            return new BringBackOutcome.NotThere();
        }
        final String theirs = TaskInventory.ofAnotherProject(summary.get(), project.name());
        if (theirs != null) {
            return refused(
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
        final String moved = ports.broughtBackAt(container);
        if (moved != null) {
            final TaskLaunch.PartsRefused partsRefused = ports.partsRefused();
            return refused(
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
                || (request.base() != null && "FROM".equals(request.base().source()))) {
            return refused(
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
            return refused(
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
            return refused(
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
            return refused(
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
                return refused(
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
                return refused(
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
        if (request.model() != null) {
            final TaskProfile profile = ports.keptProfile(container);
            if (profile != null && !request.model().equals(profile.model())) {
                return refused(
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
            return refused(
                    reporter, container, project.name(), StartRefusal.EFFORT_GONE, null, gone);
        }
        // Handed to its agent again from its record, as its model is: another would change
        // nothing, and say nothing.
        if (request.effort() != null) {
            final TaskProfile profile = ports.keptProfile(container);
            if (profile != null && !request.effort().equals(profile.effort())) {
                return refused(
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
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.WRONG_USE,
                    null,
                    String.valueOf(ex.getMessage()));
        }
        final String recorded = summary.get().repository();
        if (named != null
                && !named.isBlank()
                && recorded != null
                && !recorded.isBlank()
                && !named.equals(recorded)) {
            return refused(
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
        final String otherKind = otherKind(container);
        if (otherKind != null) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    otherKind);
        }

        if (!(summary.get().running() && goingIn && request.prompt() == null)) {
            // Its last run's record, session and result, which this start replaces.
            final RunSettling.Before before;
            try {
                before =
                        RunSettling.of(context).keepBeforeStart(container, summary.get().running());
            } catch (java.io.IOException ex) {
                return refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.LAST_RUN_NOT_KEPT,
                        null,
                        "what the last run of "
                                + container
                                + " left could not be kept, so it was not started: "
                                + ex.getMessage());
            }
            if (before == RunSettling.Before.TOO_SOON) {
                return refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.LAST_RUN_JUST_ENDED,
                        null,
                        "the last run of "
                                + container
                                + " ended just now and how cannot be read yet; start it again in"
                                + " about ten seconds");
            }
        }

        if (summary.get().running()) {
            return running(reporter, goingIn, container, project);
        }

        // A stopped task brought back to run its agent with nobody attached, by a prompt or from
        // its inbox, waits while the account's starts are held; one a person goes into does not.
        final String heldBack =
                ports.runsUnattended() || !goingIn && ports.continuesFromInbox(container)
                        ? ports.held()
                        : null;
        if (heldBack != null) {
            return refused(
                    reporter, container, project.name(), StartRefusal.STARTS_HELD, null, heldBack);
        }
        // Where a stopped unattended task resumes its certificate is read first: one that ended
        // does not come back to run on its word.
        final @Nullable String certificateEnded =
                ports.runsUnattended() || !goingIn && ports.continuesFromInbox(container)
                        ? new TaskState(context).certificateEnd(container)
                        : null;
        if (certificateEnded != null) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.CERTIFICATION_REFUSED,
                    null,
                    "its certificate ended at " + certificateEnded);
        }
        final TaskProfile profile = ports.keptProfile(container);
        final Path runtime = context.paths().tasks().containerState(container);
        if (!java.nio.file.Files.isDirectory(runtime) && new TaskState(context).saved(container)) {
            final BringBackOutcome stopped =
                    savedTask(reporter, out, err, container, project, profile);
            if (stopped != null) {
                return stopped;
            }
        }
        // A repository its project no longer names takes its own settings with it; the task
        // still comes back, on its project's.
        Repository worked = null;
        if (recorded != null && !recorded.isBlank()) {
            try {
                worked = GateSupport.repository(project, recorded);
            } catch (ProjectException ex) {
                worked = null;
            }
        }
        try {
            final StartRefusal credentials =
                    ports.credentialsRefused(project, worked, profile, container, reporter);
            if (credentials != null) {
                return new BringBackOutcome.Refused(container, project.name(), credentials, null);
            }
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.CREDENTIAL_REFUSED,
                    null,
                    String.valueOf(ex.getMessage()));
        } catch (ProjectException ex) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.WRONG_USE,
                    null,
                    String.valueOf(ex.getMessage()));
        }
        if (!ports.hooksReady(reporter.notices())) {
            return new BringBackOutcome.Refused(
                    container, project.name(), StartRefusal.MACHINE_UNSUPPORTED, null);
        }
        return resumed(reporter, out, err, container, project, recorded);
    }

    /** What a running task is answered: gone into, run again, or refused for running. */
    private BringBackOutcome running(
            final LaunchReporter reporter,
            final boolean goingIn,
            final String container,
            final Project project)
            throws java.io.IOException {
        // Its live helpers need current stop hooks even when no new task is being started.
        if (!ports.hooksReady(reporter.notices())) {
            return new BringBackOutcome.Refused(
                    container, project.name(), StartRefusal.MACHINE_UNSUPPORTED, null);
        }
        // A person at a terminal who gave no prompt goes into it, whatever its agent does.
        if (goingIn && request.prompt() == null) {
            RunLimit.goneInto(context.paths().tasks().containerState(container));
            return new BringBackOutcome.Running(container, project.name(), 0, null);
        }
        // Up is not running: an agent whose run ended in a container still up is started
        // again in it, as the task list says of it, and only a run still going is refused.
        // Without a prompt only an unattended task's is, from its inbox.
        final boolean ended = runEnded.test(container);
        if (ended && (request.prompt() != null || ports.continuesFromInbox(container))) {
            // A run again in a container still up runs an agent with nobody attached too.
            final String heldRerun = ports.held();
            if (heldRerun != null) {
                return refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.STARTS_HELD,
                        BringBackOutcome.RUNNING,
                        heldRerun);
            }
            return new BringBackOutcome.Rerun(container, project.name());
        }
        if (goingIn) {
            return new BringBackOutcome.Running(container, project.name(), 0, null);
        }
        if (ended) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_RUNNING,
                    BringBackOutcome.RUNNING,
                    container
                            + " is up and its agent's run has ended; start it again with"
                            + " --prompt to run it,\n"
                            + "       or go into it with 'porelo task attach "
                            + container
                            + "'.");
        }
        return refused(
                reporter,
                container,
                project.name(),
                StartRefusal.TASK_RUNNING,
                BringBackOutcome.RUNNING,
                container
                        + " is already running\n"
                        + "       go into it with 'porelo task attach "
                        + container
                        + "'.");
    }

    /**
     * What a task kept only in its durable record answers when its tokens cannot come back.
     *
     * @return The answer, or {@code null} when its tokens are there.
     */
    private @Nullable BringBackOutcome savedTask(
            final LaunchReporter reporter,
            final PrintWriter out,
            final PrintWriter err,
            final String container,
            final Project project,
            final @Nullable TaskProfile profile) {
        final TaskHelpers saved =
                TaskHelpers.readFrom(context.paths().tasks().taskRecord(container));
        final boolean needsTokens =
                saved.helpers().stream()
                        .anyMatch(
                                helper ->
                                        "gate".equals(helper.name())
                                                || "vault".equals(helper.name()));
        context.openIfShut(needsTokens, true, err);
        final Optional<TaskSecrets.Tokens> keptTokens =
                needsTokens
                        ? new TaskSecrets(context).read(container)
                        : Optional.of(new TaskSecrets.Tokens(null, null));
        if (keptTokens.isPresent() && TaskControl.tokensLost(saved, keptTokens.get())) {
            // Before its credentials: no key stored now brings back the tokens it was never
            // kept with, so a refusal naming a credential sends a person the wrong way.
            final int code =
                    ResumeLines.render(
                            new TaskControl.Resumed(
                                    TaskControl.Outcome.TOKENS_NOT_KEPT,
                                    0,
                                    saved.helpers().size(),
                                    null,
                                    null,
                                    java.util.List.of()),
                            container,
                            out,
                            err,
                            null);
            return new BringBackOutcome.PredatesRestart(
                    container, project.name(), code, StartRefusal.TASK_PREDATES_RESTART);
        }
        if (keptTokens.isEmpty()) {
            ports.credentialRefusal(
                    new TaskLaunch.CredentialRefusal(
                            profile == null || profile.agent() == null ? "" : profile.agent(),
                            true,
                            null));
            final int code =
                    ResumeLines.render(
                            new TaskControl.Resumed(
                                    TaskControl.Outcome.NEEDS_VAULT,
                                    0,
                                    saved.helpers().size(),
                                    null,
                                    null,
                                    java.util.List.of()),
                            container,
                            out,
                            err,
                            null);
            return new BringBackOutcome.NeedsVault(
                    container, project.name(), code, StartRefusal.VAULT_LOCKED);
        }
        return null;
    }

    /** Puts a task back among its conversations and runs its resume. */
    private BringBackOutcome resumed(
            final LaunchReporter reporter,
            final PrintWriter out,
            final PrintWriter err,
            final String container,
            final Project project,
            final @Nullable String recorded)
            throws java.io.IOException {
        // Into the project's conversations again: a task that existed before its project named a
        // transport, or before a machine took part in it, was never enrolled, and starting it again
        // left it outside - its messages were queued to a transport that had no account for it.
        // Enrolling keeps what exists, so it is harmless each time; what it cannot do is said, and
        // the task comes back all the same, its workspace being in it.
        final Path state = context.paths().tasks().containerState(container);
        if (java.nio.file.Files.isDirectory(state)) {
            ports.steps().recordIn(state);
        }
        // Its agent as its start recorded it, so the room shows it by the name it had.
        final TaskProfile recordedProfile = ports.keptProfile(container);
        if (recordedProfile != null
                && recordedProfile.settingsHash() != null
                && !recordedProfile.settingsHash().isEmpty()
                && recorded != null
                && !recorded.isBlank()) {
            try {
                ports.settingsMovedOn(
                        request.projectFile(),
                        project.name(),
                        GateSupport.repository(project, recorded),
                        reporter.notices());
            } catch (ProjectException ex) {
                TaskLaunch.warn(
                        reporter.notices(),
                        StartLines.PREFIX
                                + "cannot compare the task's recorded repository settings: "
                                + ex.getMessage());
            }
        }
        final String outside =
                new org.fuin.porelo.app.messaging.TaskConversations(context)
                        .enroll(
                                project,
                                container,
                                recordedProfile == null ? null : recordedProfile.agent(),
                                ports.steps());
        if (outside != null) {
            TaskLaunch.warn(
                    reporter.notices(),
                    StartLines.PREFIX + outside,
                    "       it starts again, outside the conversation; its messages wait until it is"
                            + " in");
        }
        // A task made before its box opened to its agent, or before agents were told about it, gets
        // both now; and its guide as this version writes it, where its container mounts one.
        try {
            ports.informed(project, container);
        } catch (final java.io.IOException ex) {
            TaskLaunch.warn(
                    reporter.notices(),
                    StartLines.PREFIX
                            + "its mailbox or its guide could not be made ready: "
                            + ex.getMessage(),
                    "       it starts again; its agent may not reach its mailbox or know about it");
        }
        // A task brought back at a pull request or at another task's waiting push starts its next
        // run there before its agent runs, always as the task recorded it: a start that names no
        // part carries the default ones, which are not the task's.
        final RunPlace inState =
                RunPlace.readFrom(context.paths().tasks().containerState(container));
        final RunPlace resumedAt =
                inState != null
                        ? inState
                        : RunPlace.readFrom(context.paths().tasks().taskRecord(container));
        if (resumedAt != null && resumedAt.beginsRun()) {
            ports.beginRun(container, resumedAt);
        }
        // Its workspace, its branch and its uncommitted changes are all in that container. What has
        // to be started again is everything that lives on the host, which is what resume does.
        final org.fuin.porelo.app.model.StartSteps steps = ports.steps();
        steps.at(container);
        steps.started(StartStep.Step.HELPERS);
        try {
            final TaskControl.Resumed resumed = new TaskControl(context).resume(container);
            final int code =
                    ResumeLines.render(resumed, container, out, ports.reporting(err), null);
            if (code == 0) {
                // Brought back, it works again: an end a stop wrote no longer holds, so a restart
                // of the host after this finds it interrupted, not stopped.
                new TaskRunRecords(context).runStarted(container);
            }
            // Only once it runs again: its container takes the move, and its gate serves the fetch.
            final String unmoved =
                    code == 0 && resumedAt != null && resumedAt.beginsRun()
                            ? ports.atPinnedHead(container, resumedAt)
                            : null;
            if (unmoved != null) {
                reporter.say(StartRefusal.RUN_PLACE_NOT_REACHED, false, unmoved);
                steps.reasoned(java.util.List.of(unmoved));
                steps.finish(69);
                return new BringBackOutcome.Refused(
                        container, project.name(), StartRefusal.RUN_PLACE_NOT_REACHED, null);
            }
            steps.finish(code);
            return resumeAnswer(container, project.name(), code, resumed.outcome());
        } catch (CommandException ex) {
            steps.dependencyFailed(ex.standardError());
            throw ex;
        } catch (RuntimeException ex) {
            steps.reasoned(
                    java.util.List.of(java.util.Objects.requireNonNullElse(ex.getMessage(), "")));
            steps.finish(70);
            throw ex;
        } finally {
            steps.clear();
        }
    }

    /** Returns the answer for what a resume came to, in the contract's words. */
    static BringBackOutcome resumeAnswer(
            final String container,
            final String project,
            final int code,
            final TaskControl.Outcome outcome) {
        final StartRefusal reason = code == 0 ? null : resumeRefusal(outcome);
        return switch (outcome) {
            case NEEDS_VAULT -> new BringBackOutcome.NeedsVault(container, project, code, reason);
            case PREDATES_RESTART, TOKENS_NOT_KEPT ->
                    new BringBackOutcome.PredatesRestart(container, project, code, reason);
            case ALREADY_RUNNING -> new BringBackOutcome.Running(container, project, code, reason);
            case RESUMED, NO_HELPERS_RECORDED, HELPERS_INCOMPLETE, NOT_TAKEN_BACK ->
                    new BringBackOutcome.Resume(container, project, code, reason);
            default -> {
                if (reason == null) {
                    yield new BringBackOutcome.NotResumed(container, project, code);
                }
                if (code != reason.exitCode()) {
                    // Loud, as the answer it maps onto refuses such a pair.
                    throw new IllegalArgumentException(
                            "an answer's code is its reason's exit code: "
                                    + reason
                                    + " answers "
                                    + reason.exitCode()
                                    + ", not "
                                    + code);
                }
                yield new BringBackOutcome.Refused(container, project, reason, null);
            }
        };
    }

    /** Why a resume that ended with an exit code other than 0 was refused. */
    static @Nullable StartRefusal resumeRefusal(final TaskControl.Outcome outcome) {
        return switch (outcome) {
            case NEEDS_VAULT -> StartRefusal.VAULT_LOCKED;
            case PREDATES_RESTART, TOKENS_NOT_KEPT -> StartRefusal.TASK_PREDATES_RESTART;
            case HELPERS_INCOMPLETE, NOT_TAKEN_BACK -> StartRefusal.HELPERS_NOT_UP;
            case NOT_A_TASK -> StartRefusal.WRONG_USE;
            case NO_CONTAINER -> StartRefusal.CONTAINER_GONE;
            default -> null;
        };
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
    private @Nullable String otherKind(final String container) {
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
     * Says whether the agent of a task whose container is up has ended its run, by the reading the
     * task list takes for {@code ENDED}, and with nothing of it still live.
     *
     * <p>That reading alone let a second agent start beside a live one: an end at the time limit is
     * recorded before the stop that may fail, a log can read as ended while its waiter still waits,
     * and a person's agent in the task's session writes no log at all. So a run counts as ended
     * only when nothing waits on it and no agent runs in the container; what cannot be read counts
     * as running, and the start then refuses.
     */
    private boolean runEndedOnMachine(final String container) {
        final TaskProfile profile = ports.keptProfile(container);
        if (profile == null || profile.agent() == null) {
            return false;
        }
        final Path state = context.paths().tasks().containerState(container);
        if (AgentEnding.of(context).about(container, true, profile.agent(), state) == null) {
            return false;
        }
        return !RunLimit.mayBeWaitedOn(state, RunLimit.Waiter::alive)
                && !agentMayRunIn(context, ports.installedAgents(), container, profile.agent());
    }

    /**
     * Says whether the task's agent may run in its container: a process of its binary is there,
     * started by a run or by a person in the session alike, or the container's processes or the
     * agent's binary cannot be read.
     *
     * @param context The machine.
     * @param agents Where the installed agents come from.
     * @param container The task's container.
     * @param agent The task's agent.
     * @return {@code true} when it may.
     */
    static boolean agentMayRunIn(
            final PoreloContext context,
            final Supplier<InstalledAgents> agents,
            final String container,
            final String agent) {
        final String binary = agentBinaryName(agents, agent);
        if (binary == null) {
            return true;
        }
        final Optional<java.util.List<java.util.List<String>>> processes =
                context.podman().processes(container);
        return processes.isEmpty()
                || processes.get().stream().anyMatch(words -> runsBinary(words, binary));
    }

    /** Returns the bare name of an installed agent's binary, or {@code null} when none is read. */
    private static @Nullable String agentBinaryName(
            final Supplier<InstalledAgents> agents, final String agent) {
        try (InstalledAgents installed = agents.get()) {
            return installed.find(agent).map(found -> found.definition().binary()).orElse(null);
        } catch (RuntimeException ex) {
            // An agent that cannot be asked has no binary to tell its process by.
            return null;
        }
    }

    /**
     * Says whether a process runs a binary: by any of its words, which may be the binary's path
     * after an interpreter and its options, a script named after it, or the title the program gave
     * itself. A tmux process is not the agent, though its command line may name the agent it
     * started.
     */
    private static boolean runsBinary(final java.util.List<String> words, final String binary) {
        if (words.isEmpty() || baseName(words.get(0)).equals("tmux")) {
            return false;
        }
        return words.stream()
                .map(TaskBringBack::baseName)
                .anyMatch(
                        name ->
                                name.equals(binary)
                                        || name.equals(binary + ".js")
                                        || name.equals(binary + ".mjs")
                                        || name.equals(binary + ".cjs"));
    }

    private static String baseName(final String word) {
        return word.substring(word.lastIndexOf('/') + 1);
    }
}
