package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.runtime.RuntimeUnreachable;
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

    /**
     * What bringing back a stopped task is refused with on a runtime that cannot start it again.
     */
    static final String RESTART_UNSUPPORTED =
            "this machine's container runtime cannot start a stopped container again, so a stopped"
                    + " task cannot come back";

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
        this.runEnded =
                runEnded == null
                        ? container -> RunEndedReading.onMachine(context, ports, container)
                        : runEnded;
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
            // A run to begin keeps the task's reservation until it has begun, so a second start in
            // between is refused rather than finding the last run ended too and running a second
            // agent beside it. Not for an opening text, which the daemon refuses unrun.
            heldForRun = beginsRun(found, goingIn) && ports.opening() == null;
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

    /** Whether the caller runs the task's agent next, in a container that is up. */
    private boolean beginsRun(final BringBackOutcome found, final boolean goingIn) {
        return found instanceof BringBackOutcome.Rerun
                || found instanceof BringBackOutcome.Resume back
                        && back.code() == 0
                        && (request.prompt() != null
                                || !goingIn && ports.continuesFromInbox(back.container()));
    }

    /**
     * Refuses bringing a task back: says why once, in the words of {@link StartLines}, and answers
     * with the reason, whose exit code the answer carries; {@code action} is the word the contract
     * calls the refusal by, or {@code null} for one it names none for.
     */
    static BringBackOutcome.Refused refused(
            final LaunchReporter reporter,
            final String container,
            final String project,
            final StartRefusal reason,
            final @Nullable String action,
            final String... detail) {
        reporter.say(reason, false, detail);
        return new BringBackOutcome.Refused(container, project, reason, action);
    }

    /** Refuses a task that is gone, or is not the one its caller checked. */
    static BringBackOutcome.Refused notTheCheckedOne(
            final LaunchReporter reporter, final String container, final String project) {
        return refused(
                reporter,
                container,
                project,
                StartRefusal.RIGHTS_CHANGED,
                null,
                container
                        + " was removed, replaced or changed while its start was checked; nothing"
                        + " was started, start it again");
    }

    /**
     * Refuses bringing a task back because the container runtime could not be asked about it, which
     * says nothing about whether its container exists.
     */
    private static BringBackOutcome.Refused runtimeNotAsked(
            final LaunchReporter reporter,
            final String container,
            final String project,
            final @Nullable String said) {
        return refused(
                reporter,
                container,
                project,
                StartRefusal.RECORD_UNREADABLE,
                null,
                "the container runtime could not be asked: " + said);
    }

    private BringBackOutcome steps(final LaunchReporter reporter, final boolean goingIn)
            throws java.io.IOException {
        if (request.dryRun()
                || request.landedRefusal() != null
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
        final Project read;
        try {
            read = context.projectReader().read(request.projectFile());
        } catch (RuntimeException ex) {
            // Not this method's refusal to make: the launch reads the same file and says what is
            // wrong with it far better than a guess here would.
            return new BringBackOutcome.NotThere();
        }

        // A runtime that cannot list its containers says nothing about this one: refused before
        // anything is enrolled, written or begun. Until its container is known, the task is
        // named as the request names it.
        final String container;
        try {
            request = ports.adopt(read, reporter.notices());
            container = ports.startContainer(read);
        } catch (CommandException ex) {
            return runtimeNotAsked(reporter, request.task(), read.name(), ex.getMessage());
        }
        // In the class its own start chose, whatever this one's machine reads.
        final Project project;
        try {
            project = WorkTarget.classedOf(context, read, container);
        } catch (final ProjectException | java.io.UncheckedIOException ex) {
            return refused(
                    reporter,
                    container,
                    read.name(),
                    StartRefusal.RECORD_UNREADABLE,
                    null,
                    String.valueOf(ex.getMessage()));
        }
        // What a person is asked from here on names the task in the step log.
        try (PersonWait.Within _ = PersonWait.start(() -> container)) {
            return broughtBack(reporter, goingIn, project, container, false);
        }
    }

    /**
     * Brings the task back or answers for it.
     *
     * @param credentialAsked Whether this start asked about the task's credential already, before
     *     it stopped the task: then it is not decided a second time.
     */
    private BringBackOutcome broughtBack(
            final LaunchReporter reporter,
            final boolean goingIn,
            final Project project,
            final String container,
            final boolean credentialAsked)
            throws java.io.IOException {
        final PrintWriter out = reporter.out();
        final PrintWriter err = reporter.err();
        final Optional<org.fuin.porelo.runtime.ContainerSummary> summary;
        try {
            summary =
                    context.containers().poreloTasks().stream()
                            .filter(found -> found.name().equals(container))
                            .findFirst();
        } catch (CommandException ex) {
            return runtimeNotAsked(reporter, container, project.name(), ex.getMessage());
        }
        if (summary.isEmpty() && ports.again() != null) {
            return notTheCheckedOne(reporter, container, project.name());
        }
        if (summary.isEmpty()) {
            if (parts.newTaskRefusal().apply(project.name(), request.task()).isEmpty()) {
                new TaskReservations(context).checkClaim(project.name(), request.task(), container);
            }
            return new BringBackOutcome.NotThere();
        }
        // Stopped, it comes back only as the same container: on a runtime that cannot start one
        // again it is refused before it is reserved, its ended run settled or its saved state
        // read, and before it is enrolled, its mailbox or guide written or its run begun.
        if (!summary.get().running() && context.restarts().isEmpty()) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.MACHINE_UNSUPPORTED,
                    null,
                    RESTART_UNSUPPORTED);
        }
        // Beside it: its rules are verified and its helpers enter its run through the runtime's
        // processes.
        if (!summary.get().running() && context.processes().isEmpty()) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.MACHINE_UNSUPPORTED,
                    null,
                    org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                            "starting a task again"));
        }
        // Beside it: it comes back only where every protection Porelo counts on is kept.
        if (!summary.get().running()) {
            final Optional<String> missing =
                    RuntimeGuarantees.missing(context.facts().guarantees());
            if (missing.isPresent()) {
                return refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.MACHINE_UNSUPPORTED,
                        null,
                        missing.get());
            }
            final Optional<StartResult.Refused> runtime =
                    RuntimeCheck.here(parts.features()).refusalOf(summary.get().runtime());
            if (runtime.isPresent()) {
                return refused(
                        reporter,
                        container,
                        project.name(),
                        runtime.get().reason(),
                        null,
                        runtime.get().detail().toArray(String[]::new));
            }
        }
        final BringBackChecks checks = new BringBackChecks(context, ports);
        // A run again in a container still up: refused before anything of its last run is touched.
        final boolean runsAgain;
        BringBackOutcome kept;
        try {
            kept = checks.refusal(request, reporter, goingIn, project, container, summary.get());
            final boolean asks =
                    kept == null && summary.get().running() && runsByItself(goingIn, container);
            runsAgain = asks && runEnded.test(container);
            if (runsAgain) {
                kept = rerunRefused(reporter, container, project);
            }
            if (asks && !runsAgain) {
                // Its run may end from here on: nothing of it is touched before it is asked about.
                kept = checks.tooSoon(reporter, project, container);
            } else if (kept == null) {
                // Stopped, it is refused before its last run is settled, as one still up is.
                kept =
                        !summary.get().running() && runsByItself(goingIn, container)
                                ? certificateRefused(reporter, container, project)
                                : null;
                if (kept == null) {
                    kept =
                            checks.kept(
                                    request, reporter, goingIn, project, container, summary.get());
                }
            }
        } catch (CommandException ex) {
            return runtimeNotAsked(reporter, container, project.name(), ex.getMessage());
        }
        if (kept != null) {
            return kept;
        }
        final String recorded = summary.get().repository();

        if (summary.get().running()) {
            return running(reporter, goingIn, container, project, runsAgain);
        }
        final String unwatched =
                SettledWatch.choiceOf(context, container) == null ? null : ports.unwatched();
        if (unwatched != null) {
            return refused(
                    reporter, container, project.name(), StartRefusal.NOT_SET_UP, null, unwatched);
        }
        // A stopped task brought back to run its agent with nobody attached, by a prompt or from
        // its inbox, waits while the account's starts are held; one a person goes into waits only
        // for the host's hold for the reason down.
        final boolean unattended = runsByItself(goingIn, container);
        final String heldBack = ports.held(unattended);
        if (heldBack != null) {
            return refused(
                    reporter, container, project.name(), StartRefusal.STARTS_HELD, null, heldBack);
        }
        // Asked here alone, so the resume below does not weigh again and answer another way.
        final String memoryShort =
                hostRead() ? StartMemory.refusal(context, project.limits()) : null;
        if (memoryShort != null) {
            final TaskControl.Resumed never = new TaskResumer(context).neverComesBack(container);
            if (never != null) {
                return resumeAnswer(
                        container,
                        project.name(),
                        ResumeLines.render(never, container, out, ports.reporting(err), null),
                        never.outcome());
            }
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.MEMORY_SHORT,
                    null,
                    memoryShort);
        }
        // Its container starts again: not while a part of the installation it needs is being
        // taken out.
        final Optional<StartResult.Refused> takenOut = StartFeatures.refusal(parts);
        if (takenOut.isPresent()) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    takenOut.orElseThrow().reason(),
                    null,
                    takenOut.orElseThrow().detail().toArray(String[]::new));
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
                    credentialAsked
                            ? null
                            : ports.credentialsRefused(
                                    project, worked, profile, container, reporter);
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
        // Read again: it may have ended while the start waited for a sign-in.
        final BringBackOutcome certificate =
                unattended ? certificateRefused(reporter, container, project) : null;
        if (certificate != null) {
            return certificate;
        }
        if (!ports.hooksReady(reporter.notices())) {
            return new BringBackOutcome.Refused(
                    container, project.name(), StartRefusal.MACHINE_UNSUPPORTED, null);
        }
        return resumed(reporter, out, err, container, project, recorded, unattended, goingIn);
    }

    /** Whether this machine's kind can be read; where it cannot, the next check refuses for it. */
    private boolean hostRead() {
        try {
            parts.hostForge().getAsBoolean();
            return true;
        } catch (final org.fuin.porelo.app.messaging.HostPerson.Refused ex) {
            return false;
        }
    }

    /** Whether this start runs the task's agent with nobody attached. */
    private boolean runsByItself(final boolean goingIn, final String container) {
        return ports.runsUnattended() || !goingIn && ports.continuesFromInbox(container);
    }

    /**
     * Refuses running the agent of a task whose certificate ended: its gate would take nothing the
     * run makes. The task is certified anew whether its container is up or stopped.
     */
    private @Nullable BringBackOutcome certificateRefused(
            final LaunchReporter reporter, final String container, final Project project) {
        final String ended = new TaskState(context).certificateEnd(container);
        return ended == null
                ? null
                : refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.CERTIFICATION_REFUSED,
                        null,
                        certificateEndedWords(container, ended));
    }

    /** Says when a task's certificate ended and how the task is certified anew. */
    static String certificateEndedWords(final String container, final String ended) {
        return "its certificate ended at "
                + ended
                + "; certify it anew with 'porelo task certify "
                + container
                + "' and start it again";
    }

    /**
     * Refuses a run again in a container still up for a hold, for its ended certificate or for the
     * credential it runs on.
     */
    private @Nullable BringBackOutcome rerunRefused(
            final LaunchReporter reporter, final String container, final Project project) {
        final BringBackOutcome held = rerunHeld(reporter, container, project);
        if (held != null) {
            return held;
        }
        final BringBackOutcome certificate = certificateRefused(reporter, container, project);
        if (certificate != null) {
            return certificate;
        }
        final TaskProfile profile = ports.keptProfile(container);
        final StartRefusal credential =
                profile == null
                        ? null
                        : ports.servingCredentialRefused(profile, container, reporter);
        return credential == null
                ? null
                : new BringBackOutcome.Refused(container, project.name(), credential, null);
    }

    /** Refuses a run again in a container still up, which runs an agent with nobody attached. */
    private @Nullable BringBackOutcome rerunHeld(
            final LaunchReporter reporter, final String container, final Project project) {
        final String held = ports.held(true);
        return held == null
                ? null
                : refused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.STARTS_HELD,
                        BringBackOutcome.RUNNING,
                        held);
    }

    /**
     * What a running task is answered: gone into, run again, or refused for running.
     *
     * @param credentialAsked Whether this start asked about the task's credential already.
     */
    private BringBackOutcome running(
            final LaunchReporter reporter,
            final boolean goingIn,
            final String container,
            final Project project,
            final boolean credentialAsked)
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
            // Looked at again: a hold may have been set or the certificate have ended while the
            // start waited for a sign-in, and a run may have ended only since the first look.
            final boolean byItself = runsByItself(goingIn, container);
            BringBackOutcome refusedNow =
                    credentialAsked || !byItself
                            ? rerunHeld(reporter, container, project)
                            : rerunRefused(reporter, container, project);
            if (refusedNow == null && byItself) {
                refusedNow = certificateRefused(reporter, container, project);
            }
            if (refusedNow != null) {
                return refusedNow;
            }
            // Written already, but for a run that ended only since the first look.
            ports.placeMoved(container);
            final BringBackOutcome notKept =
                    new BringBackChecks(context, ports).keepEnded(reporter, project, container);
            if (notKept != null) {
                return notKept;
            }
            final RunPlace at = ports.opening() == null ? placeOf(container) : null;
            if (at != null && at.beginsRun()) {
                return begunAnew(reporter, goingIn, container, project);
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
        return alreadyRunning(reporter, container, project.name());
    }

    /** Refuses a second agent beside the one that works. */
    static BringBackOutcome alreadyRunning(
            final LaunchReporter reporter, final String container, final String project) {
        return refused(
                reporter,
                container,
                project,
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
                                                || CredentialWiring.isBroker(helper.name()));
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

    /**
     * Says how many undecided held items the task's next run at its place lapses, before it begins;
     * nothing where there are none.
     */
    private void sayLapsing(
            final LaunchReporter reporter, final String container, final String place) {
        final int lapsing;
        try {
            lapsing =
                    new org.fuin.porelo.gate.review.HoldJournal(
                                    context.paths().gate().reviewHolds())
                            .lapsing(container, place);
        } catch (final java.io.UncheckedIOException
                | IllegalStateException
                | IllegalArgumentException ex) {
            TaskLaunch.warn(
                    reporter.notices(),
                    StartLines.PREFIX
                            + "cannot read which held items of the earlier run lapse: "
                            + ex.getMessage());
            return;
        }
        if (lapsing > 0) {
            TaskLaunch.warn(
                    reporter.notices(),
                    StartLines.PREFIX
                            + lapsing
                            + (lapsing == 1
                                    ? " held item of the earlier run lapses"
                                    : " held items of the earlier run lapse"));
        }
    }

    /** The place a task recorded, or {@code null}. */
    private @Nullable RunPlace placeOf(final String container) {
        final RunPlace inState =
                RunPlace.readFrom(context.paths().tasks().containerState(container));
        return inState != null
                ? inState
                : RunPlace.readFrom(context.paths().tasks().taskRecord(container));
    }

    /**
     * Stops a task whose run at its place ended with its container still up, and brings it back:
     * its next run reads the place anew, and its gate shows what that run is pinned to.
     */
    private BringBackOutcome begunAnew(
            final LaunchReporter reporter,
            final boolean goingIn,
            final String container,
            final Project project)
            throws java.io.IOException {
        final String id = context.recordedId(container);
        final TaskControl.Stopped stopped =
                new TaskControl(context)
                        .stop(container, context.containers().stateOf(id == null ? container : id));
        if (stopped.outcome() != TaskControl.Outcome.STOPPED || !stopped.surviving().isEmpty()) {
            return refused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_RUNNING,
                    BringBackOutcome.RUNNING,
                    container
                            + " could not be stopped for its next run; stop it with 'porelo task stop "
                            + container
                            + "' and start it again");
        }
        // Reserved anew below as every stopped task is; another start in between refuses this one.
        ports.releaseReservation();
        return broughtBack(reporter, goingIn, project, container, true);
    }

    /** Puts a task back among its conversations and runs its resume. */
    private BringBackOutcome resumed(
            final LaunchReporter reporter,
            final PrintWriter out,
            final PrintWriter err,
            final String container,
            final Project project,
            final @Nullable String recorded,
            final boolean unattended,
            final boolean goingIn)
            throws java.io.IOException {
        // The runtime is asked for its container first: one that cannot be asked refuses the
        // resume before the task is enrolled, informed or its run begun. A container it confirms
        // gone goes on, and the resume answers that it is gone.
        try {
            context.containers().idOf(container);
        } catch (final RuntimeUnreachable ex) {
            return runtimeNotAsked(reporter, container, project.name(), ex.getMessage());
        }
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
        final org.fuin.porelo.app.messaging.TaskConversations conversations =
                new org.fuin.porelo.app.messaging.TaskConversations(context);
        final String outside =
                conversations.enroll(
                        project,
                        container,
                        recordedProfile == null ? null : recordedProfile.agent(),
                        ports.steps());
        if (outside != null) {
            TaskLaunch.warn(
                    reporter.notices(),
                    StartLines.PREFIX + outside,
                    conversations.comesInLater()
                            ? "       it starts again and is not in its chat yet; Porelo takes it in"
                                    + " by itself as soon as it can, and its messages wait until then"
                            : "       it starts again, outside the conversation; its messages wait"
                                    + " until it is in");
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
        final RunPlace resumedAt = placeOf(container);
        if (resumedAt != null && resumedAt.beginsRun()) {
            sayLapsing(reporter, container, resumedAt.heldUnder(project.name()));
            ports.beginRun(container, resumedAt);
        }
        // Its workspace, its branch and its uncommitted changes are all in that container. What has
        // to be started again is everything that lives on the host, which is what resume does.
        final org.fuin.porelo.app.model.StartSteps steps = ports.steps();
        steps.at(container);
        ports.bringsUp();
        steps.started(StartStep.Step.HELPERS);
        try {
            final java.util.concurrent.atomic.AtomicReference<@Nullable String> heldNow =
                    new java.util.concurrent.atomic.AtomicReference<>();
            // Looked at again right before its container starts, under the locks an emergency
            // stop and the host's hold are set under: a hold set since the first look keeps it
            // stopped, and a stop that comes now finds it running. An attended bring-back too,
            // which the host's hold for the reason down holds.
            final Optional<TaskControl.Resumed> started =
                    new StartsHolds(context)
                            .unlessHeld(
                                    () -> {
                                        heldNow.set(ports.held(unattended));
                                        return heldNow.get() != null
                                                ? Optional.<TaskControl.Resumed>empty()
                                                : Optional.of(
                                                        new TaskResumer(context)
                                                                .resumeWeighed(container));
                                    });
            if (started.isEmpty()) {
                final String held = java.util.Objects.requireNonNullElse(heldNow.get(), "");
                steps.reasoned(java.util.List.of(held));
                steps.finish(StartRefusal.STARTS_HELD.exitCode());
                return refused(
                        reporter, container, project.name(), StartRefusal.STARTS_HELD, null, held);
            }
            final TaskControl.Resumed resumed = started.get();
            if (resumed.directory() != null) {
                ports.hostDirectoryRefused(resumed.directory());
            }
            if (resumed.outcome() == TaskControl.Outcome.ALREADY_RUNNING
                    && new BringBackChecks(context, ports).runsAgent(request, goingIn, container)) {
                // Another start brought it up since this one listed it: its agent may work.
                steps.finish(StartRefusal.TASK_RUNNING.exitCode());
                return alreadyRunning(reporter, container, project.name());
            }
            final int code =
                    ResumeLines.render(resumed, container, out, ports.reporting(err), null);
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
        if (reason != null && code != reason.exitCode()) {
            // Loud, as the answer it maps onto refuses such a pair, whatever word it takes.
            throw new IllegalArgumentException(
                    "an answer's code is its reason's exit code: "
                            + reason
                            + " answers "
                            + reason.exitCode()
                            + ", not "
                            + code);
        }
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
            case FILTER_BEING_TAKEN_OUT -> StartRefusal.FILTER_BEING_TAKEN_OUT;
            case FORGE_BEING_TAKEN_OUT -> StartRefusal.FORGE_BEING_TAKEN_OUT;
            case GVISOR_BEING_TAKEN_OUT -> StartRefusal.GVISOR_BEING_TAKEN_OUT;
            case FEATURES_UNCHECKED -> StartRefusal.START_FAILED;
            case MEMORY_SHORT -> StartRefusal.MEMORY_SHORT;
            case LAST_RUN_NOT_KEPT -> StartRefusal.LAST_RUN_NOT_KEPT;
            case LAST_RUN_JUST_ENDED -> StartRefusal.LAST_RUN_JUST_ENDED;
            case NOT_A_TASK, HOST_DIRECTORY_REFUSED -> StartRefusal.WRONG_USE;
            case NO_CONTAINER -> StartRefusal.CONTAINER_GONE;
            case RUNTIME_UNREACHABLE -> StartRefusal.RECORD_UNREADABLE;
            case LOAN_REFUSED -> StartRefusal.CREDENTIAL_REFUSED;
            case RESTART_UNSUPPORTED, GUARANTEE_MISSING -> StartRefusal.MACHINE_UNSUPPORTED;
            case BLOCK_OPEN -> StartRefusal.NETWORK_BLOCK_OPEN;
            case BLOCK_UNREADABLE, BLOCK_UNREADABLE_KEPT -> StartRefusal.NETWORK_BLOCK_UNREADABLE;
            case EGRESS_RULES_DIFFER -> StartRefusal.EGRESS_RULES_DIFFER;
            default -> null;
        };
    }
}
