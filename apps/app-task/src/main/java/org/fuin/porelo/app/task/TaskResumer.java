package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.BuildsNeed;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.SourceBuilds;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.signing.SigningShim;
import org.fuin.porelo.app.task.TaskControl.Outcome;
import org.fuin.porelo.app.task.TaskControl.Resumed;
import org.fuin.porelo.app.taskstate.HelperEndings;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.ScreenFile;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.TaskRestarts;
import org.fuin.porelo.shield.TaskEntry;
import org.jspecify.annotations.Nullable;

/**
 * Resuming a task, for {@link TaskControl}: its container and the helpers it recorded, and the MCP
 * sockets a restarted daemon opens again.
 *
 * <p>{@link #resume(String)} takes the task's resume reservation and lock itself, so no caller
 * reaches a resume without them.
 */
final class TaskResumer {

    private static final String NO_PROCESS_START =
            "The recorded namespace helper does not say when its process started; make a fresh start with"
                    + " 'porelo task run'.";

    private final PoreloContext context;

    private final org.fuin.porelo.core.feature.FeatureLocks features;

    private final java.util.function.BooleanSupplier hostForge;

    /**
     * Constructor.
     *
     * @param context Where podman and the paths come from.
     */
    TaskResumer(PoreloContext context) {
        this(
                context,
                org.fuin.porelo.core.feature.FeatureLocks.system(),
                () -> new org.fuin.porelo.app.messaging.HostPerson(context).present());
    }

    /**
     * Constructor with the feature locks a start checks, for a test.
     *
     * @param context Where podman and the paths come from.
     * @param features The machine's feature locks.
     * @param hostForge Whether tasks run on a host, which holds a token of its forge.
     */
    TaskResumer(
            PoreloContext context,
            org.fuin.porelo.core.feature.FeatureLocks features,
            java.util.function.BooleanSupplier hostForge) {
        this.context = context;
        this.features = features;
        this.hostForge = hostForge;
    }

    /**
     * Whether a task a restart took down lost a token its saved helpers need, so it cannot come
     * back whole.
     *
     * @param saved The helpers its start saved.
     * @param tokens What the vault kept for it.
     * @return {@code true} when its gate or one of its brokers would start without a token.
     */
    static boolean tokensLost(TaskHelpers saved, TaskSecrets.Tokens tokens) {
        final boolean gated = saved.helpers().stream().anyMatch(h -> "gate".equals(h.name()));
        return gated && tokens.gate() == null
                || BrokerTokens.of(saved, Path.of("")).stream()
                        .anyMatch(needed -> needed.kept(tokens) == null);
    }

    /**
     * Starts a stopped task again, with the workspace it already has.
     *
     * <p>The container is started rather than rebuilt, so the agent's work, its branch and its
     * uncommitted changes are all still there. What has to be started again is everything that
     * lives on the host - the credential proxy, the git gate, the clearance watcher - none of which
     * can be reconstructed from the container, which is why each was written down when the task
     * first ran.
     *
     * @param container Container name.
     * @return What happened.
     */
    Resumed resume(String container) {
        return resume(container, false);
    }

    /**
     * As {@link #resume(String)}, for a caller that weighed the person's memory for this task
     * itself, so it is not weighed a second time with another answer.
     *
     * @param container Container name.
     * @return What happened.
     */
    Resumed resumeWeighed(final String container) {
        return resume(container, true);
    }

    /**
     * Says why a stopped task can never come back, whatever memory is free, so nobody stops another
     * task for it. Reads the task's own files and changes nothing: a vault that is there is not
     * opened, so tokens it does not hold are found by the resume itself.
     *
     * @param container Container name.
     * @return What a resume would answer, or {@code null} when none of these holds.
     */
    @Nullable Resumed neverComesBack(final String container) {
        final Path state = context.paths().tasks().containerState(container);
        final boolean here = Files.isDirectory(state);
        if (!here && !new TaskState(context).saved(container)) {
            return new Resumed(Outcome.PREDATES_RESTART, 0, 0, null, null, List.of());
        }
        final TaskHelpers kept =
                TaskHelpers.readFrom(here ? state : context.paths().tasks().taskRecord(container));
        final int helpers = kept.helpers().size();
        if (lacksStartInstant(kept)) {
            return new Resumed(
                    Outcome.HELPERS_INCOMPLETE,
                    0,
                    helpers,
                    null,
                    here ? state : null,
                    List.of(NO_PROCESS_START));
        }
        // Asked of a stopped task: what a resume would refuse it with.
        final String earlier = earlierNetwork(container, kept, false);
        if (earlier != null) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    helpers,
                    null,
                    here ? state : null,
                    List.of(earlier));
        }
        return !here
                        && !CredentialWiring.hasVault(context)
                        && tokensLost(kept, new TaskSecrets.Tokens(null, null))
                ? new Resumed(Outcome.TOKENS_NOT_KEPT, 0, helpers, null, null, List.of())
                : null;
    }

    private Resumed resume(final String container, final boolean weighed) {

        if (!ContainerName.isTask(container)) {
            return new Resumed(Outcome.NOT_A_TASK, 0, 0, null, null, List.of());
        }
        // Its rules are verified and its helpers enter its run through the runtime's processes: a
        // runtime without them refuses before a reservation, a lock or a rules check is made, so a
        // stopped task stays stopped and a running one keeps running with its helpers.
        if (context.processes().isEmpty()) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    0,
                    null,
                    null,
                    List.of(
                            org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                    "starting a task again")));
        }
        // One resume of a task at a time, across the daemon and 'task attach': both passed the "is
        // it running" check, both started the helpers, and the second set overwrote the first's pid
        // files and was left running.
        final Path lock =
                TaskLifecycle.resumeLock(
                        context.paths().tasks().containerState(container), container);
        final java.util.Optional<TaskReservations.Lease> reserved;
        try {
            reserved = new TaskReservations(context).resume(container);
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            // The reservation asks the runtime's listing first: one that cannot list says
            // nothing about this container, before anything is started or changed.
            return unreachable(ex.getMessage(), 0, null);
        }
        try (var reservation = reserved.orElse(null);
                HelperStarts starts = HelperStarts.armed(context)) {
            return FileLocks.holding(
                    lock,
                    () -> {
                        final Resumed resumed = resumeHeld(container, starts, weighed);
                        if (resumed.outcome() == Outcome.RESUMED
                                || resumed.outcome() == Outcome.NO_HELPERS_RECORDED) {
                            worksAgain(container);
                        }
                        return resumed;
                    });
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * Opens the run of a task that is back, whichever command brought it back: an end a stop wrote
     * no longer holds, so a restart of the host after this finds it interrupted, not stopped. A
     * record that cannot be written is said and leaves the task up.
     */
    private void worksAgain(final String container) {
        try {
            new TaskRunRecords(context).runStarted(container);
        } catch (IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelo: the new run of " + container + " was not recorded: " + ex.getMessage(),
                    "the new run of a task brought back was not recorded",
                    ex);
        }
    }

    /**
     * Answers that the runtime could not be asked, before any helper started or anything changed.
     *
     * @param said What the runtime said, if anything.
     * @param recorded The helpers recorded for the task, none of them started.
     * @param logs The task's state directory, or {@code null}.
     * @return The answer.
     */
    private static Resumed unreachable(
            final @Nullable String said, final int recorded, final @Nullable Path logs) {
        return new Resumed(
                Outcome.RUNTIME_UNREACHABLE,
                0,
                recorded,
                null,
                logs,
                List.of(java.util.Objects.requireNonNullElse(said, "runtime did not answer")));
    }

    /**
     * Puts back the program a certified task's git signs with, which its container mounts: a
     * restart of the machine empties the runtime directory, and an earlier start may have left it
     * without, or half written: it is made executable last.
     */
    private void signingPutBack(final Path state) throws IOException {
        if (Files.isRegularFile(state.resolve(TaskState.CERTIFIERS))
                && !Files.isExecutable(state.resolve(SigningShim.FILE))) {
            SigningShim.prepare(state, context.limits());
        }
    }

    /**
     * Puts back the token files of the task's broker that are missing or empty, each from the
     * vault, before anything of the task is touched. The broker makes none on a resume: a new token
     * would be worth nothing to the container, which holds the one it was made with.
     *
     * @return The refusal, or {@code null} when every file holds its token.
     */
    private @Nullable Resumed tokensPutBack(
            final String container, final TaskHelpers recorded, final Path state) {
        final List<BrokerTokens.Needed> missing = BrokerTokens.missing(recorded, state);
        if (missing.isEmpty()) {
            return null;
        }
        final java.util.Optional<TaskSecrets.Tokens> kept =
                new TaskSecrets(context).read(container);
        final List<BrokerTokens.Needed> lost =
                missing.stream()
                        .filter(needed -> kept.isEmpty() || needed.kept(kept.get()) == null)
                        .toList();
        if (!lost.isEmpty()) {
            return new Resumed(
                    kept.isEmpty() ? Outcome.NEEDS_VAULT : Outcome.TOKENS_NOT_KEPT,
                    0,
                    recorded.helpers().size(),
                    null,
                    state,
                    lost.stream().map(needed -> needed.said() + " is missing").toList());
        }
        try {
            for (final BrokerTokens.Needed needed : missing) {
                BrokerTokens.write(
                        needed.file(),
                        java.util.Objects.requireNonNull(needed.kept(kept.orElseThrow()), "kept"));
            }
        } catch (IOException ex) {
            return new Resumed(
                    Outcome.HELPERS_INCOMPLETE,
                    0,
                    recorded.helpers().size(),
                    null,
                    state,
                    List.of("a missing token could not be put back: " + ex.getMessage()));
        }
        return null;
    }

    /**
     * Keeps what the last run of a stopped task left, before it comes back without it: its end, and
     * the file it hands back. A file that cannot be kept stays where it is and is said; no agent
     * starts here that could write over it.
     *
     * @return The refusal, or {@code null} to go on.
     */
    private @Nullable Resumed lastRunKept(
            final String container,
            final int helpers,
            final @Nullable Path logs,
            final boolean restored,
            final List<String> problems) {
        Outcome refused = null;
        final List<String> said = new ArrayList<>();
        try {
            if (RunSettling.of(context).keepBeforeStart(container, false)
                    == RunSettling.Before.TOO_SOON) {
                refused = Outcome.LAST_RUN_JUST_ENDED;
                said.add(BringBackChecks.justEnded(container));
            }
        } catch (final IOException ex) {
            refused = Outcome.LAST_RUN_NOT_KEPT;
            said.add(
                    "what the last run of "
                            + container
                            + " left could not be kept: "
                            + ex.getMessage());
        }
        if (refused != null) {
            if (restored) {
                try {
                    new TaskState(context).dropRestored(container);
                } catch (final IOException ex) {
                    said.add("could not take back what was put back: " + ex.getMessage());
                }
            }
            return new Resumed(refused, 0, helpers, null, restored ? null : logs, said);
        }
        try {
            TaskResult.of(context).keepBeforeAgent(container);
        } catch (final TaskResult.NotKept ex) {
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(
                            context.paths().tasks().containerState(container));
            // An attended task's agent is refused with it as the person goes in: said there, once.
            if (profile == null || profile.mode() != org.fuin.porelo.wire.TaskMode.AGENT) {
                problems.add(ex.unsaved(container));
            }
        }
        return null;
    }

    /** The ports of the account's other running tasks, each with its task's name. */
    private java.util.Map<Integer, String> othersRunning(final String container) {
        try {
            return new TaskPorts(context).ofRunning(container);
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * Has the task's ports held again, under the lock every choice of ports is made under: two
     * tasks that come back at once, or a start beside them, then never share one.
     *
     * @return Whether they are held, or the task is recorded with none.
     */
    private boolean portsHeld(
            final String container,
            final TaskHelpers recorded,
            final Path state,
            final List<String> problems,
            final List<ProcessHandle> own,
            final HelperStarts starts) {
        final List<TaskHelpers.Helper> keepers =
                recorded.helpers().stream()
                        .filter(helper -> NetworkServices.KEEPER.equals(helper.name()))
                        .toList();
        if (keepers.isEmpty()) {
            return true;
        }
        try {
            return FileLocks.holding(
                    context.paths().tasks().portsLock(),
                    () -> {
                        if (!TaskLifecycle.alive(state.resolve(NetworkServices.KEEPER + ".pid"))) {
                            final String taken =
                                    NetworkServices.taken(
                                            recorded.helpers(), othersRunning(container));
                            if (taken != null) {
                                problems.add(taken);
                                return false;
                            }
                        }
                        return start(
                                        recorded,
                                        keepers::contains,
                                        null,
                                        state,
                                        problems,
                                        own,
                                        starts)
                                == keepers.size();
                    });
        } catch (final IOException ex) {
            problems.add("the task's ports could not be held: " + ex.getMessage());
            return false;
        }
    }

    private Resumed resumeHeld(
            final String container, final HelperStarts starts, final boolean weighed) {
        final TaskIdentities.Result identity;
        final boolean matches;
        try {
            identity = new TaskIdentities(context).lookup(container, null);
            matches =
                    !(identity instanceof TaskIdentities.Found found)
                            || new TaskIdentities(context).matches(found.identity());
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            return unreachable(ex.getMessage(), 0, null);
        }
        if (identity instanceof TaskIdentities.Refused refused
                && refused.reason() != TaskIdentities.Reason.MISSING) {
            throw new TaskReservations.ContainerNameTaken(container, "", "", null, null);
        }
        if (!matches) {
            throw new TaskReservations.ContainerNameTaken(container, "", "", null, null);
        }
        final Path state = context.paths().tasks().containerState(container);
        TaskHelpers recorded = TaskHelpers.readFrom(state);
        Path logs = Files.isDirectory(state) ? state : null;

        try {
            if (context.containers().idOf(container).isEmpty()) {
                return new Resumed(Outcome.NO_CONTAINER, 0, 0, null, null, List.of());
            }
        } catch (final RuntimeUnreachable ex) {
            return unreachable(ex.getMessage(), recorded.helpers().size(), logs);
        }

        // A container that is already up has nothing to resume, and starting its helpers a second
        // time is not harmless: each one writes the same pid file, so the earlier process is no
        // longer named by anything and nothing reaps it. Measured - two resumes of a running task
        // left two 'shield watch' processes re-parented to init, which 'task stop' then reported as
        // "4 of 4 stopped" while they went on running. Symmetrical with stopping a task that has
        // already gone: doing it twice is not an error, it is simply already done.
        final boolean up;
        final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> listed;
        try {
            listed =
                    context.containers().poreloTasks().stream()
                            .filter(task -> task.name().equals(container))
                            .findFirst();
            up = listed.isPresent() && listed.get().running();
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            return unreachable(ex.getMessage(), recorded.helpers().size(), logs);
        }
        final TaskHelpers known =
                Files.isDirectory(state)
                        ? recorded
                        : TaskHelpers.readFrom(context.paths().tasks().taskRecord(container));
        final String earlier = earlierNetwork(container, known, up);
        if (earlier != null) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(earlier));
        }
        // Read before anything else of it is judged: what cannot be told is never taken for none.
        final HostDirectories.@Nullable Held directory;
        try {
            directory =
                    directoryOf(
                            listed.map(org.fuin.porelo.runtime.ContainerSummary::id).orElse(null));
        } catch (final IOException ex) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(NOT_COMPARED + ": " + ex.getMessage()));
        }
        if (up) {
            // A start that broke off before it was compared left it up unseen.
            final Resumed other =
                    directoryDiffers(
                            container, state, directory, List.of(), 0, recorded, null, logs,
                            List.of(), true);
            if (other != null) {
                return other;
            }
            // Up already, and an agent's session may come up in it next: its loaded rules are
            // compared with the recorded ones first, and it is stopped, never removed, where they
            // differ.
            final Resumed differ =
                    rulesDiffer(container, state, List.of(), 0, recorded, null, logs, List.of());
            if (differ != null) {
                return differ;
            }
            if (!new org.fuin.porelo.app.taskstate.CarriedFolders(context.paths(), container)
                    .complete()) {
                // Porelo ended while it carried, and nobody was left to stop the container.
                final List<String> said = new ArrayList<>();
                said.add(
                        "the files "
                                + container
                                + " is given are not all in it, since putting them in broke off");
                return new Resumed(
                        unwind(container, state, List.of(), true, said)
                                ? Outcome.HELPERS_INCOMPLETE
                                : Outcome.NOT_TAKEN_BACK,
                        0,
                        recorded.helpers().size(),
                        null,
                        logs,
                        List.copyOf(said));
            }
            // Shown again on today's enforcement. Stopped, never removed, where something was
            // reached; a probe that showed nothing readable refuses the session and leaves a
            // session already in it be.
            final Resumed refused =
                    blockNotShown(
                            container, state, recorded, List.of(), 0, null, logs, List.of(), true);
            if (refused != null) {
                return refused;
            }
            return new Resumed(
                    Outcome.ALREADY_RUNNING, 0, recorded.helpers().size(), null, logs, List.of());
        }

        final java.util.Optional<NetworkServices.Ports> networkPorts =
                NetworkServices.recorded(known.helpers());
        final String portTaken = NetworkServices.taken(known.helpers(), othersRunning(container));
        if (portTaken != null
                && !TaskLifecycle.alive(state.resolve(NetworkServices.HELPER + ".pid"))) {
            return new Resumed(
                    Outcome.HELPERS_INCOMPLETE,
                    0,
                    known.helpers().size(),
                    null,
                    logs,
                    List.of(portTaken));
        }

        // Stopped, it comes back only as the same container, which a runtime may not start again:
        // asked before anything is put back, stopped, cleared or started, so a runtime without it
        // leaves the task as it was.
        final TaskRestarts restarts = context.restarts().orElse(null);
        if (restarts == null) {
            return new Resumed(
                    Outcome.RESTART_UNSUPPORTED,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of());
        }
        // Beside it: its rules are verified and its helpers enter its run through the runtime's
        // processes, so a runtime without them leaves the task as it was.
        final org.fuin.porelo.runtime.container.TaskProcesses processes =
                context.processes().orElse(null);
        if (processes == null) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(
                            org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                    "starting a task again")));
        }
        // Beside it, before anything is touched: it comes back only where every protection Porelo
        // counts on for a task is kept, as it was started only where they were.
        final java.util.Optional<String> missing =
                RuntimeGuarantees.missing(context.facts().guarantees());
        if (missing.isPresent()) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(missing.get()));
        }
        // Beside it: on the runtime its container was made for, never on another.
        final java.util.Optional<StartResult.Refused> runtime =
                RuntimeCheck.here(features)
                        .refusalOf(
                                listed.map(org.fuin.porelo.runtime.ContainerSummary::runtime)
                                        .orElse(null));
        if (runtime.isPresent()) {
            return new Resumed(
                    switch (runtime.get().reason()) {
                        case GVISOR_BEING_TAKEN_OUT -> Outcome.GVISOR_BEING_TAKEN_OUT;
                        case START_FAILED -> Outcome.FEATURES_UNCHECKED;
                        default -> Outcome.GUARANTEE_MISSING;
                    },
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    runtime.get().detail());
        }
        // Beside it: only with the very directory of this host it was made with, never without it.
        final Resumed changed =
                directoryRefuses(
                        directory == null ? null : directory::refuseChanged,
                        container,
                        state,
                        List.of(),
                        recorded,
                        null,
                        logs,
                        List.of());
        if (changed != null) {
            return changed;
        }
        // Beside it: without pasta's mapping it would come back without a way to its gate.
        final java.util.Optional<String> unreached =
                context.host()
                        .flatMap(
                                host ->
                                        HostNetwork.refusal(
                                                host,
                                                context.containers()
                                                        .imageOf(container)
                                                        .map(image -> image[1])
                                                        .orElse(null)));
        if (unreached.isPresent()) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(unreached.get()));
        }

        if (context.host().isEmpty()
                && known.helpers().stream()
                        .anyMatch(helper -> CredentialWiring.isBroker(helper.name()))) {
            return new Resumed(
                    Outcome.GUARANTEE_MISSING,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(
                            org.fuin.porelo.app.base.RuntimeRole.HOST.refusal(
                                    "a task with a brokered credential")));
        }

        final String memoryShort =
                weighed
                        ? null
                        : StartMemory.refusal(
                                context,
                                identity instanceof TaskIdentities.Found found
                                        ? found.identity().project()
                                        : null);
        if (memoryShort != null) {
            final Resumed never = neverComesBack(container);
            if (never != null) {
                return never;
            }
            return new Resumed(
                    Outcome.MEMORY_SHORT,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(memoryShort));
        }

        // Before anything is put back or started, as at a first start: a part of the installation
        // the task needs that is being taken out refuses it.
        final java.util.Optional<StartResult.Refused> takenOut =
                StartFeatures.refusal(features, hostForge);
        if (takenOut.isPresent()) {
            return new Resumed(
                    switch (takenOut.get().reason()) {
                        case FILTER_BEING_TAKEN_OUT -> Outcome.FILTER_BEING_TAKEN_OUT;
                        case FORGE_BEING_TAKEN_OUT -> Outcome.FORGE_BEING_TAKEN_OUT;
                        default -> Outcome.FEATURES_UNCHECKED;
                    },
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    takenOut.get().detail());
        }

        // Before anything is put back or started: such a task comes back only by a fresh start.
        if (lacksStartInstant(recorded)) {
            return new Resumed(
                    Outcome.HELPERS_INCOMPLETE,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of(NO_PROCESS_START));
        }
        // Before anything is put back or started too: what the task was lent stands, or it stays
        // stopped, whatever it is started for.
        final TaskLoans.Refused unlent =
                TaskLoans.recordedRefusal(
                        context,
                        known,
                        Files.isDirectory(state)
                                ? state
                                : context.paths().tasks().taskRecord(container));
        if (unlent != null) {
            return new Resumed(
                    unlent.locked() ? Outcome.NEEDS_VAULT : Outcome.LOAN_REFUSED,
                    0,
                    known.helpers().size(),
                    null,
                    logs,
                    List.of(unlent.why()));
        }
        boolean restored = false;
        if (!Files.isDirectory(state)) {
            // The whole directory is gone, which happens when the machine restarts. A task whose
            // state was saved is brought back from it; one started before that was kept still
            // cannot be - answered before podman is asked, so the operator gets a sentence about
            // what happened rather than crun's about a path.
            final TaskState saved = new TaskState(context);
            if (!saved.saved(container)) {
                return new Resumed(Outcome.PREDATES_RESTART, 0, 0, null, null, List.of());
            }
            final TaskHelpers savedHelpers =
                    TaskHelpers.readFrom(context.paths().tasks().taskRecord(container));
            if (lacksStartInstant(savedHelpers)) {
                return new Resumed(
                        Outcome.HELPERS_INCOMPLETE,
                        0,
                        savedHelpers.helpers().size(),
                        null,
                        null,
                        List.of(NO_PROCESS_START));
            }
            final boolean gated =
                    savedHelpers.helpers().stream()
                            .anyMatch(helper -> "gate".equals(helper.name()));
            final boolean proxied =
                    savedHelpers.helpers().stream()
                            .anyMatch(helper -> CredentialWiring.isBroker(helper.name()));
            TaskSecrets.Tokens tokens = new TaskSecrets.Tokens(null, null);
            if (gated || proxied) {
                final java.util.Optional<TaskSecrets.Tokens> kept =
                        new TaskSecrets(context).read(container);
                if (kept.isEmpty()) {
                    return new Resumed(
                            Outcome.NEEDS_VAULT,
                            0,
                            savedHelpers.helpers().size(),
                            null,
                            null,
                            List.of());
                }
                tokens = kept.get();
                if (tokensLost(savedHelpers, tokens)) {
                    return new Resumed(
                            Outcome.TOKENS_NOT_KEPT,
                            0,
                            savedHelpers.helpers().size(),
                            null,
                            null,
                            List.of());
                }
            }
            try {
                saved.restore(container);
                // A mount whose source is gone fails the container's start: the screen's directory
                // was in the runtime directory the restart emptied.
                ScreenFile.prepare(state);
                // The container still holds the same tokens in its environment.
                for (final BrokerTokens.Needed needed : BrokerTokens.of(savedHelpers, state)) {
                    BrokerTokens.write(
                            needed.file(),
                            java.util.Objects.requireNonNull(needed.kept(tokens), "kept"));
                }
                recorded = withGateToken(state, tokens.gate());
            } catch (IOException ex) {
                final List<String> said = new ArrayList<>();
                said.add("could not put back what the restart took: " + ex.getMessage());
                try {
                    saved.dropRestored(container);
                } catch (IOException left) {
                    said.add("could not take back what was put back: " + left.getMessage());
                }
                return new Resumed(
                        Outcome.HELPERS_INCOMPLETE,
                        0,
                        savedHelpers.helpers().size(),
                        null,
                        null,
                        List.copyOf(said));
            }
            logs = state;
            restored = true;
        } else {
            final Resumed lost = tokensPutBack(container, recorded, state);
            if (lost != null) {
                return lost;
            }
        }

        try {
            signingPutBack(state);
        } catch (IOException ex) {
            return new Resumed(
                    Outcome.HELPERS_INCOMPLETE,
                    0,
                    recorded.helpers().size(),
                    null,
                    logs,
                    List.of("could not put back the program that signs its commits: " + ex));
        }

        final List<String> problems = new ArrayList<>();
        final Resumed lastRun =
                lastRunKept(container, recorded.helpers().size(), logs, restored, problems);
        if (lastRun != null) {
            return lastRun;
        }
        if (NoAgent.recorded(context, container)) {
            McpWiring.stop(context, container);
            recorded =
                    new TaskHelpers(
                            recorded.helpers().stream()
                                    .filter(helper -> !McpWiring.HELPER.equals(helper.name()))
                                    .toList());
        }
        new TaskDone(context.paths()).clear(container);
        new TaskResult(context.paths()).clear(container);
        try {
            new org.fuin.porelo.app.taskstate.CarriedFolders(context.paths(), container).begin();
        } catch (IOException ex) {
            // Kept, the mark would call a container ready that was given only a part.
            throw new java.io.UncheckedIOException(ex);
        }
        try {
            new HelperEndings(state).forget();
        } catch (IOException ex) {
            problems.add("could not forget why its last helpers ended: " + ex.getMessage());
        }
        try {
            SettledWatch.startedAgain(state);
        } catch (IOException ex) {
            // Kept, the next stop of the task would let it be removed.
            throw new java.io.UncheckedIOException(ex);
        }
        try {
            // Brought back, it runs nothing until a run gives it a limit of its own: an earlier
            // run's deadline ended it soon after, and its clean-up stopped it.
            RunLimit.usedAgain(state);
        } catch (IOException ex) {
            if (RunLimit.cleanUp(state) != null) {
                // Brought back with it, the task would be stopped or removed for its last run.
                throw new java.io.UncheckedIOException(ex);
            }
            problems.add("could not close the time limit of its last run: " + ex.getMessage());
        }
        try {
            recorded = deferredBuilds(recorded, container);
        } catch (IOException ex) {
            problems.add("could not prepare the deferred builds reader: " + ex.getMessage());
        }
        recorded = buildsWatched(recorded);
        recordLacks(
                container,
                state,
                listed.map(org.fuin.porelo.runtime.ContainerSummary::runtime)
                        .flatMap(TaskRuntime::of),
                problems);
        if (recorded.helpers().isEmpty()) {
            final Resumed moved =
                    directoryRefuses(
                            directory == null ? null : directory::renew,
                            container,
                            state,
                            List.of(),
                            recorded,
                            null,
                            logs,
                            problems);
            if (moved != null) {
                return moved;
            }
            restarts.startAgain(container);
            final Resumed other =
                    directoryDiffers(
                            container, state, directory, List.of(), 0, recorded, null, logs,
                            problems, false);
            if (other != null) {
                return other;
            }
            final Resumed differ =
                    rulesDiffer(container, state, List.of(), 0, recorded, null, logs, problems);
            if (differ != null) {
                return differ;
            }
            final Resumed uncarried =
                    notCarried(container, state, List.of(), 0, recorded, null, logs, problems);
            if (uncarried != null) {
                return uncarried;
            }
            TaskRunner.of(context).trustCertificates(container);
            final Resumed refused =
                    blockNotShown(
                            container, state, recorded, List.of(), 0, null, logs, problems, false);
            if (refused != null) {
                return refused;
            }
            return new Resumed(
                    Outcome.NO_HELPERS_RECORDED, 0, 0, null, logs, List.copyOf(problems), restored);
        }

        final String drift = imageDrift(container);

        // The helpers the container needs come first, as at the first start.
        final List<ProcessHandle> own = new ArrayList<>();
        // Counted by the start of the others, among which it runs already.
        int started =
                portsHeld(container, recorded, state, problems, own, starts)
                        ? start(
                                recorded,
                                helper -> TaskHelpers.BEFORE.equals(helper.phase()),
                                null,
                                state,
                                problems,
                                own,
                                starts)
                        : 0;
        final long before =
                recorded.helpers().stream()
                        .filter(helper -> TaskHelpers.BEFORE.equals(helper.phase()))
                        .count();
        if (started < before) {
            // Not started without them: a container whose broker never came up ran with nothing
            // behind its address, and the resume that answered 70 left it so.
            return new Resumed(
                    unwind(container, state, own, false, problems)
                            ? Outcome.HELPERS_INCOMPLETE
                            : Outcome.NOT_TAKEN_BACK,
                    started,
                    recorded.helpers().size(),
                    drift,
                    logs,
                    List.copyOf(problems));
        }

        // Guarded from here on: a container start the hook refused threw past the rollback, and
        // the broker started for it ran on with no poststop hook ever coming to reap it.
        boolean containerStarted = false;
        try {
            final Resumed moved =
                    directoryRefuses(
                            directory == null ? null : directory::renew,
                            container,
                            state,
                            own,
                            recorded,
                            drift,
                            logs,
                            problems);
            if (moved != null) {
                return moved;
            }
            restarts.startAgain(container);
            containerStarted = true;
            final Resumed other =
                    directoryDiffers(
                            container, state, directory, own, started, recorded, drift, logs,
                            problems, false);
            if (other != null) {
                return other;
            }
            // Before anything enters it or serves its agent: the rules its hook loaded are the ones
            // its start recorded, or it is taken down with the helpers started before it.
            final Resumed differ =
                    rulesDiffer(container, state, own, started, recorded, drift, logs, problems);
            if (differ != null) {
                return differ;
            }
            final Resumed uncarried =
                    notCarried(container, state, own, started, recorded, drift, logs, problems);
            if (uncarried != null) {
                return uncarried;
            }
            // Before its authority and its session are set up: refused here, they are as they were.
            final boolean credential =
                    recorded.helpers().stream()
                            .anyMatch(helper -> CredentialWiring.BROKER.equals(helper.name()));
            final String brokerUnreached =
                    recorded.helpers().stream()
                                    .anyMatch(helper -> CredentialWiring.isBroker(helper.name()))
                            ? CredentialWiring.unreached(
                                    TaskRunner.of(context),
                                    container,
                                    CredentialWiring.called(credential))
                            : null;
            if (brokerUnreached != null) {
                problems.add(brokerUnreached);
                return new Resumed(
                        unwind(container, state, own, true, problems)
                                ? Outcome.HELPERS_INCOMPLETE
                                : Outcome.NOT_TAKEN_BACK,
                        started,
                        recorded.helpers().size(),
                        drift,
                        logs,
                        List.copyOf(problems));
            }
            if (networkPorts.isPresent()) {
                try {
                    NetworkServices.unrecorded(context)
                            .forward(container, networkPorts.get(), securityClass(container));
                } catch (final NetworkServices.Down ex) {
                    problems.add(String.valueOf(ex.getMessage()));
                    return new Resumed(
                            unwind(container, state, own, true, problems)
                                    ? Outcome.HELPERS_INCOMPLETE
                                    : Outcome.NOT_TAKEN_BACK,
                            started,
                            recorded.helpers().size(),
                            drift,
                            logs,
                            List.copyOf(problems));
                }
            }
            TaskRunner.of(context).trustCertificates(container);
            TaskRunner.of(context).startScreenWriter(container);
            final String unseen = TaskRunner.of(context).startView(container);
            if (unseen != null) {
                problems.add(unseen);
            }

            // The run, not only whether it runs: the helpers after the start enter its namespace.
            TaskEntry process;
            String unasked = null;
            try {
                process =
                        TaskEntry.current(context.containers(), processes, container).orElse(null);
            } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
                process = null;
                unasked = ex.getMessage();
            }
            if (process == null) {
                problems.add(
                        unasked == null
                                ? "the container did not come up; see " + state
                                : "whether the container came up could not be asked: " + unasked);
                return new Resumed(
                        unwind(container, state, own, true, problems)
                                ? Outcome.HELPERS_INCOMPLETE
                                : Outcome.NOT_TAKEN_BACK,
                        started,
                        recorded.helpers().size(),
                        drift,
                        logs,
                        List.copyOf(problems));
            }

            started +=
                    start(
                            recorded,
                            helper -> TaskHelpers.AFTER.equals(helper.phase()),
                            process,
                            state,
                            problems,
                            own,
                            starts);
        } catch (RuntimeException ex) {
            final List<String> left = new ArrayList<>();
            try {
                if (!unwind(container, state, own, containerStarted, left)) {
                    left.forEach(
                            ProgramLog.lines(
                                    "porelo: ", "a failed return of a task left something behind"));
                }
            } catch (RuntimeException rollback) {
                // The start's own failure is what the caller must hear; the rollback's goes with
                // it.
                ex.addSuppressed(rollback);
            }
            throw ex;
        }
        if (started < recorded.helpers().size()) {
            // Left up, a task missing its gate or its watcher ran on, and the next resume answered
            // that it was already running without ever starting what was missing.
            return new Resumed(
                    unwind(container, state, own, true, problems)
                            ? Outcome.HELPERS_INCOMPLETE
                            : Outcome.NOT_TAKEN_BACK,
                    started,
                    recorded.helpers().size(),
                    drift,
                    logs,
                    List.copyOf(problems));
        }
        // Every helper is up, the clearance watcher among them: shown before anything is handed
        // back, and taken down again where it is not.
        final Resumed refused =
                blockNotShown(
                        container, state, recorded, own, started, drift, logs, problems, false);
        if (refused != null) {
            return refused;
        }
        // The task is back: from here its helpers outlive this process, however it ends.
        starts.handOn();
        if (identity instanceof TaskIdentities.Found found) {
            try {
                SourceBuilds.resumed(
                        context,
                        found.identity().project(),
                        context.containers().poreloTasks().stream()
                                .filter(each -> each.name().equals(container))
                                .map(org.fuin.porelo.runtime.ContainerSummary::repository)
                                .filter(java.util.Objects::nonNull)
                                .findFirst()
                                .orElse(null),
                        found.identity().task(),
                        container);
            } catch (RuntimeException ex) {
                // The task works without them, as at its first start.
                problems.add("its sources' builds are not followed: " + ex.getMessage());
            }
        }
        // What the source gained while the task was down reaches its gate now, and its agent hears
        // of it; before, only a new task's start brought it in.
        String brought = "";
        if (recorded.helpers().stream().anyMatch(helper -> "gate".equals(helper.name()))) {
            final TaskRefresh.Result refreshed = new TaskRefresh(context).refresh(container);
            if (refreshed.outcome() == TaskRefresh.Outcome.FAILED) {
                problems.add(
                        "its repository could not be brought up to its source: "
                                + refreshed.detail());
            } else if (refreshed.outcome() == TaskRefresh.Outcome.MOVED) {
                brought = TaskRefresh.said(refreshed);
            }
        }
        return new Resumed(
                Outcome.RESUMED,
                started,
                recorded.helpers().size(),
                drift,
                logs,
                List.copyOf(problems),
                restored,
                brought);
    }

    /**
     * Why an agent's session was not made anew in a running task.
     *
     * @param lines What is said.
     * @param task What became of the task.
     */
    record SessionRefusal(List<String> lines, After task) {

        /** What became of a task a session was refused in. */
        enum After {
            /** Stopped with its helpers, as one whose probe reached something is. */
            STOPPED(
                    " was stopped with its helpers and no session was started in it; its workspace"
                            + " and records are kept"),

            /** Left as it was, as one whose probe showed nothing readable is. */
            KEPT(" keeps running with its helpers; no new session was started in it"),

            /** To be stopped, and not shown to be. */
            UNCERTAIN(
                    " may still run, since it could not be stopped; no session was started in it");

            private final String said;

            After(final String said) {
                this.said = said;
            }

            /**
             * Says it of a task.
             *
             * @param container The task.
             * @return The sentence.
             */
            String of(final String container) {
                return container + said;
            }
        }

        /** Copies the lines. */
        SessionRefusal {
            lines = List.copyOf(lines);
        }
    }

    /**
     * Shows from inside a running task that its network block holds, before an agent's session is
     * made anew in it: under the task's resume reservation and lock, as a resume shows it. Where
     * something was reached the task is stopped with its helpers; where nothing readable was shown,
     * only the new session is refused, and a session already in the task goes on.
     *
     * @param container The running task.
     * @return Why the session was refused, or {@code null} when the block was shown to hold.
     */
    @Nullable SessionRefusal sessionRefused(final String container) {
        final Path state = context.paths().tasks().containerState(container);
        final Path lock = TaskLifecycle.resumeLock(state, container);
        try (var reservation = new TaskReservations(context).keep(container).orElse(null)) {
            return FileLocks.holding(
                            lock,
                            () -> {
                                final Resumed other = otherDirectory(container, state);
                                final Resumed refused =
                                        other != null
                                                ? other
                                                : blockNotShown(
                                                        container,
                                                        state,
                                                        TaskHelpers.readFrom(state),
                                                        List.of(),
                                                        0,
                                                        null,
                                                        state,
                                                        List.of(),
                                                        true);
                                return refused == null
                                        ? java.util.Optional.<SessionRefusal>empty()
                                        : java.util.Optional.of(
                                                new SessionRefusal(
                                                        refused.problems(),
                                                        switch (refused.outcome()) {
                                                            case BLOCK_UNREADABLE_KEPT,
                                                                    GUARANTEE_MISSING ->
                                                                    SessionRefusal.After.KEPT;
                                                            case NOT_TAKEN_BACK ->
                                                                    SessionRefusal.After.UNCERTAIN;
                                                            default -> SessionRefusal.After.STOPPED;
                                                        }));
                            })
                    .orElse(null);
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** Refuses a new session in a running task that has another directory of this host. */
    private @Nullable Resumed otherDirectory(final String container, final Path state) {
        final TaskHelpers recorded = TaskHelpers.readFrom(state);
        final HostDirectories.@Nullable Held directory;
        try {
            directory = directoryOf(context.containers().idOf(container).orElse(null));
        } catch (final IOException | org.fuin.porelo.core.process.CommandException ex) {
            return directoryAnswer(
                    null,
                    true,
                    0,
                    recorded,
                    null,
                    state,
                    List.of(NOT_COMPARED + ": " + ex.getMessage()));
        }
        return directoryDiffers(
                container, state, directory, List.of(), 0, recorded, null, state, List.of(), true);
    }

    /**
     * Records what the task lacks from this start on, beside its state and in its work record; one
     * no start recorded a runtime of has none beside its state.
     */
    private void recordLacks(
            final String container,
            final Path state,
            final Optional<TaskRuntime> runtime,
            final List<String> problems) {
        try {
            if (runtime.isPresent()) {
                TaskLacks.record(state, runtime.get(), context.facts());
            }
        } catch (final IOException ex) {
            problems.add("could not record which protections it lacks: " + ex.getMessage());
        }
        try {
            new TaskRunRecords(context)
                    .heldAnew(
                            container,
                            TaskProtection.of(
                                    runtime.map(TaskRuntime::word).orElse(null),
                                    TaskLacks.read(state).orElse(null)));
        } catch (final IOException ex) {
            problems.add(
                    "could not record its runtime and what it lacks in its work record: "
                            + ex.getMessage());
        }
    }

    /**
     * Shows from inside the task, as its agent's user, that its network block holds, under the
     * resume's lock and before the task is handed back. Where it is not shown, the task is stopped
     * with every helper of it, its workspace and records kept, and the answer says why.
     *
     * @param container The task, running.
     * @param state Its state directory.
     * @param recorded The helpers its start recorded, the gate among them.
     * @param own The helpers this resume started.
     * @param started How many helpers this resume started.
     * @param drift What the image's drift is, or {@code null}.
     * @param logs Where its logs are, or {@code null}.
     * @param problems What went wrong before, said with the refusal.
     * @param live Whether the task was running before this, so a session may be in it: neither a
     *     signal during the probe nor a probe that showed nothing readable takes it down then, and
     *     only one that reached something stops it.
     * @return The refusal, or {@code null} when the block was shown to hold.
     */
    private @Nullable Resumed blockNotShown(
            final String container,
            final Path state,
            final TaskHelpers recorded,
            final List<ProcessHandle> own,
            final int started,
            final @Nullable String drift,
            final @Nullable Path logs,
            final List<String> problems,
            final boolean live) {
        final List<String> said = new ArrayList<>(problems);
        final NetworkBlockCheck.Checked checked =
                NetworkBlockCheck.of(context, container)
                        .check(
                                container,
                                recorded.helpers(),
                                live
                                        ? () -> {}
                                        : () ->
                                                unwind(
                                                        container,
                                                        state,
                                                        own,
                                                        true,
                                                        new ArrayList<>()));
        return switch (checked) {
            case NetworkBlockCheck.Checked.Shown shown -> {
                shown.armed().handedOver();
                yield null;
            }
            case NetworkBlockCheck.Checked.Refused refusal -> {
                said.add(refusal.line());
                final boolean open = refusal.reason() == StartRefusal.NETWORK_BLOCK_OPEN;
                final boolean kept = live && !open;
                final boolean down =
                        refusal.armed()
                                .settle(
                                        () ->
                                                kept
                                                        ? Boolean.TRUE
                                                        : unwind(container, state, own, true, said),
                                        () -> Boolean.TRUE);
                final Outcome shown =
                        open
                                ? Outcome.BLOCK_OPEN
                                : kept ? Outcome.BLOCK_UNREADABLE_KEPT : Outcome.BLOCK_UNREADABLE;
                yield new Resumed(
                        // What could not be stopped is said, never that the task is down.
                        down ? shown : Outcome.NOT_TAKEN_BACK,
                        started,
                        recorded.helpers().size(),
                        drift,
                        logs,
                        List.copyOf(said));
            }
        };
    }

    private static final String NOT_COMPARED =
            "the directory of this host the task has cannot be compared with the one it was made"
                    + " with";

    /** A judgement of a task's directory of this host before its container starts. */
    @FunctionalInterface
    private interface DirectoryCheck {

        void run() throws IOException;
    }

    /** The directory of this host a container was made with, or {@code null} for none. */
    private HostDirectories.@Nullable Held directoryOf(final @Nullable String id)
            throws IOException {
        if (HostDirectories.known(context.paths().tasks(), id)
                instanceof HostDirectories.Known.None) {
            return null;
        }
        if (id == null) {
            throw new IOException("the runtime does not list its container");
        }
        return HostDirectories.of(context).held(id).orElse(null);
    }

    /**
     * Judges the task's directory of this host while its container is stopped. Where it refuses,
     * the helpers this resume started end again and the container never starts.
     */
    private @Nullable Resumed directoryRefuses(
            final @Nullable DirectoryCheck check,
            final String container,
            final Path state,
            final List<ProcessHandle> own,
            final TaskHelpers recorded,
            final @Nullable String drift,
            final @Nullable Path logs,
            final List<String> problems) {
        if (check == null) {
            return null;
        }
        final List<String> said = new ArrayList<>(problems);
        HostDirectoryRefused refused = null;
        try {
            check.run();
            return null;
        } catch (final HostDirectoryRefused ex) {
            refused = ex;
            said.add(String.valueOf(ex.getMessage()));
        } catch (final IOException ex) {
            said.add(NOT_COMPARED + ": " + ex.getMessage());
        }
        final boolean down = own.isEmpty() || unwind(container, state, own, false, said);
        return directoryAnswer(refused, down, 0, recorded, drift, logs, said);
    }

    /**
     * Compares the directory of this host the running container has with the one it was made with,
     * before anything of its agent's user runs in it. Another one stops it, never removes it.
     *
     * @param live Whether the task was running before this: one that cannot be read then refuses
     *     what was asked and leaves the task as it is.
     */
    private @Nullable Resumed directoryDiffers(
            final String container,
            final Path state,
            final HostDirectories.@Nullable Held directory,
            final List<ProcessHandle> own,
            final int started,
            final TaskHelpers recorded,
            final @Nullable String drift,
            final @Nullable Path logs,
            final List<String> problems,
            final boolean live) {
        if (directory == null) {
            return null;
        }
        final List<String> said = new ArrayList<>(problems);
        HostDirectoryRefused refused = null;
        try {
            HostDirectories.refuseOther(
                    context.files(), context.commands(), container, directory, context.limits());
            return null;
        } catch (final HostDirectoryRefused ex) {
            refused = ex;
            said.add(String.valueOf(ex.getMessage()));
        } catch (final IOException | org.fuin.porelo.core.process.CommandException ex) {
            said.add(NOT_COMPARED + ": " + ex.getMessage());
        }
        final boolean down = live && refused == null || unwind(container, state, own, true, said);
        return directoryAnswer(refused, down, started, recorded, drift, logs, said);
    }

    private static Resumed directoryAnswer(
            final @Nullable HostDirectoryRefused refused,
            final boolean down,
            final int started,
            final TaskHelpers recorded,
            final @Nullable String drift,
            final @Nullable Path logs,
            final List<String> said) {
        return new Resumed(
                // What could not be stopped is said, never that the task is down.
                !down
                        ? Outcome.NOT_TAKEN_BACK
                        : refused == null
                                ? Outcome.GUARANTEE_MISSING
                                : Outcome.HOST_DIRECTORY_REFUSED,
                started,
                recorded.helpers().size(),
                drift,
                logs,
                List.copyOf(said),
                false,
                "",
                down ? refused : null);
    }

    /**
     * Compares the egress rules loaded in the running task with the ones its start recorded in its
     * state, as every resume does right after it started the container or found it running. Where
     * they differ, or cannot be compared, the task is taken down through {@link #unwind}: its
     * container stopped, never removed, with the helpers this resume started and every helper of
     * its state.
     *
     * @param container The task, running.
     * @param state Its state directory.
     * @param own The helpers this resume started.
     * @param started How many helpers this resume started.
     * @param recorded The helpers its start recorded.
     * @param drift What the image's drift is, or {@code null}.
     * @param logs Where its logs are, or {@code null}.
     * @param problems What went wrong before, said with the refusal.
     * @return The refusal, or {@code null} when the loaded rules are the recorded ones.
     */
    private @Nullable Resumed rulesDiffer(
            final String container,
            final Path state,
            final List<ProcessHandle> own,
            final int started,
            final TaskHelpers recorded,
            final @Nullable String drift,
            final @Nullable Path logs,
            final List<String> problems) {
        final List<String> refused =
                EgressRulesCheck.of(context, container).refusedAgainstRecord(container);
        if (refused.isEmpty()) {
            return null;
        }
        final List<String> said = new ArrayList<>(problems);
        said.addAll(refused);
        return new Resumed(
                unwind(container, state, own, true, said)
                        ? Outcome.EGRESS_RULES_DIFFER
                        : Outcome.NOT_TAKEN_BACK,
                started,
                recorded.helpers().size(),
                drift,
                logs,
                List.copyOf(said));
    }

    /**
     * Puts what the task is given into its container again where it has no folder of this machine
     * mounted. Where a folder does not arrive the task is taken down through {@link #unwind}.
     *
     * @param container The task, running, its rules compared.
     * @param state Its state directory.
     * @param own The helpers this resume started.
     * @param started How many helpers this resume started.
     * @param recorded The helpers its start recorded.
     * @param drift What the image's drift is, or {@code null}.
     * @param logs Where its logs are, or {@code null}.
     * @param problems What went wrong before, said with the refusal.
     * @return The refusal, or {@code null} when everything is in place.
     */
    private @Nullable Resumed notCarried(
            final String container,
            final Path state,
            final List<ProcessHandle> own,
            final int started,
            final TaskHelpers recorded,
            final @Nullable String drift,
            final @Nullable Path logs,
            final List<String> problems) {
        try {
            TaskRunner.of(context).carryIn(container, true);
            return null;
        } catch (final org.fuin.porelo.app.taskstate.CarriedFolders.NotCarried ex) {
            final List<String> said = new ArrayList<>(problems);
            said.add(String.valueOf(ex.getMessage()));
            return new Resumed(
                    unwind(container, state, own, true, said)
                            ? Outcome.HELPERS_INCOMPLETE
                            : Outcome.NOT_TAKEN_BACK,
                    started,
                    recorded.helpers().size(),
                    drift,
                    logs,
                    List.copyOf(said));
        }
    }

    /**
     * Takes back a resume that failed, so that nothing of the task runs: the helpers it started, by
     * the handles it holds, its container when it started it, and whatever helper of the task's own
     * state still runs.
     *
     * <p>Under the task's resume lock, and the state is the task's own: no other start of it writes
     * there while this holds the lock.
     *
     * <p>Every helper is ended as one that did not come up is, killed once its grace has passed:
     * one still running from before, which this resume counted and did not start, was only asked,
     * and a watcher that ignores {@code SIGTERM} outlived another helper's failed resume.
     *
     * @param container The task.
     * @param state Its state directory.
     * @param own The helpers this resume started.
     * @param containerStarted Whether this resume started the container.
     * @param problems Where what is left running is said.
     * @return Whether nothing of the task is left running.
     */
    private boolean unwind(
            final String container,
            final Path state,
            final List<ProcessHandle> own,
            final boolean containerStarted,
            final List<String> problems) {
        // Checked: a stop podman refused was reported as done, and the resume said nothing of the
        // task was left running while its container was. Stopped first: a container that may
        // still run keeps its helpers and the pid files that name them, for a later stop.
        if (containerStarted && !context.containers().stop(container)) {
            problems.add(
                    container
                            + " could not be stopped and may still run; its helpers are left"
                            + " with it");
            return false;
        }
        final boolean clean =
                TaskLifecycle.endHelpers(
                        state,
                        own,
                        context.limits().machines(GateWiring.HELPER_GRACE),
                        context.limits());
        if (!clean) {
            problems.add("a helper of " + container + " could not be ended and may still run");
        }
        McpWiring.stop(context, container);
        final String left = ContainerService.clean(context, container);
        if (left != null) {
            problems.add(left);
        }
        return clean && left == null;
    }

    /**
     * Tells the gate whether the build watch comes back with the task, as a start tells it once the
     * watch started or not: a reader deferred at the start reports the pushes of this run, and a
     * task whose watch never started is told at each push that no build of it is reported.
     *
     * @param recorded The helpers this resume starts.
     * @return The same, with the gate's command line set to match.
     */
    static TaskHelpers buildsWatched(final TaskHelpers recorded) {
        final boolean watched =
                recorded.helpers().stream()
                        .anyMatch(helper -> TaskBuilds.HELPER.equals(helper.name()));
        final List<TaskHelpers.Helper> helpers = new ArrayList<>();
        for (final TaskHelpers.Helper helper : recorded.helpers()) {
            helpers.add(
                    "gate".equals(helper.name())
                            ? new TaskHelpers.Helper(
                                    helper.name(),
                                    GateWiring.watching(helper.command(), watched),
                                    helper.environment(),
                                    helper.phase())
                            : helper);
        }
        return new TaskHelpers(List.copyOf(helpers));
    }

    /** A stored token enables the reader a previous start could only defer. */
    private TaskHelpers deferredBuilds(final TaskHelpers recorded, final String container)
            throws IOException {
        if (recorded.helpers().stream()
                .anyMatch(helper -> TaskBuilds.HELPER.equals(helper.name()))) {
            return recorded;
        }
        final TaskBuilds builds = new TaskBuilds(context.paths().tasks());
        final MissingCredential missing = builds.view(container).credential();
        final List<String> command = builds.deferred(container);
        if (missing == null
                || !"builds".equals(missing.purpose())
                || command.isEmpty()
                || !BuildsNeed.answered(context, missing, command.contains("--credential"))) {
            return recorded;
        }
        final List<TaskHelpers.Helper> helpers = new ArrayList<>(recorded.helpers());
        helpers.add(
                new TaskHelpers.Helper(
                        TaskBuilds.HELPER, command, java.util.Map.of(), TaskHelpers.AFTER));
        final TaskHelpers updated = new TaskHelpers(List.copyOf(helpers));
        updated.writeTo(context.paths().tasks().containerState(container));
        new TaskState(context).save(container);
        return updated;
    }

    /**
     * Gives the gate its token back, which the saved record leaves out and the vault kept, and
     * writes it into the task's state: every later start reads the record there.
     *
     * @param state The task's state directory, its record restored.
     * @param token The gate token, or {@code null} for a task without a gate.
     * @return The record to start from.
     * @throws IOException If the record cannot be written.
     */
    static TaskHelpers withGateToken(Path state, @Nullable String token) throws IOException {
        final TaskHelpers recorded = TaskHelpers.readFrom(state);
        if (token == null) {
            return recorded;
        }
        final List<TaskHelpers.Helper> helpers = new ArrayList<>();
        for (final TaskHelpers.Helper helper : recorded.helpers()) {
            if ("gate".equals(helper.name())) {
                final java.util.Map<String, String> environment =
                        new java.util.LinkedHashMap<>(helper.environment());
                environment.put(TaskState.GATE_TOKEN, token);
                helpers.add(
                        new TaskHelpers.Helper(
                                helper.name(),
                                helper.command(),
                                java.util.Map.copyOf(environment),
                                helper.phase()));
            } else {
                helpers.add(helper);
            }
        }
        final TaskHelpers whole = new TaskHelpers(List.copyOf(helpers));
        whole.writeTo(state);
        return whole;
    }

    private static boolean lacksStartInstant(final TaskHelpers helpers) {
        return helpers.helpers().stream()
                .anyMatch(
                        helper ->
                                needsProcess(helper) && !TaskEntry.carriesStart(helper.command()));
    }

    private static boolean needsProcess(final TaskHelpers.Helper helper) {
        return "watcher".equals(helper.name());
    }

    /**
     * Gives the build watch's saved command the run it follows now, in the joined form its starter
     * writes, wherever the command named an earlier one, and adds it to one that named none.
     *
     * @param command The recorded command.
     * @param run The mark of this run.
     * @return The command to start.
     */
    static List<String> withRun(
            final List<String> command, final org.fuin.porelo.runtime.container.RunMark run) {
        final List<String> updated = new ArrayList<>();
        for (int at = 0; at < command.size(); at++) {
            final String word = command.get(at);
            if ("--run".equals(word)) {
                // The split form: its value goes with it.
                at++;
            } else if (!word.startsWith("--run=")) {
                updated.add(word);
            }
        }
        updated.add("--run=" + run.value());
        return List.copyOf(updated);
    }

    /**
     * Adds the flag that makes a broker keep the token the container already holds.
     *
     * @param command The recorded command.
     * @return The command to start.
     */
    private static List<String> reusingToken(List<String> command) {
        if (command.contains("--reuse-token")) {
            return command;
        }
        final List<String> updated = new ArrayList<>(command);
        updated.add("--reuse-token");
        return updated;
    }

    /**
     * Starts the helpers of one phase, or fewer.
     *
     * @param recorded What the task wrote down.
     * @param which Which to start.
     * @param process Container identity for helpers after its start; null before its start.
     * @param state The task's state directory.
     * @param problems Collects what could not be started, for a caller with no terminal.
     * @param own Collects the helpers this started that came up, for a resume that fails to end.
     * @param starts Starts them, and ends them when this process ends before the task is back.
     * @return How many are up, each having recorded its pid; one that did not is stopped again.
     */
    private int start(
            TaskHelpers recorded,
            java.util.function.Predicate<TaskHelpers.Helper> which,
            @Nullable TaskEntry process,
            Path state,
            List<String> problems,
            List<ProcessHandle> own,
            HelperStarts starts) {

        int started = 0;
        final List<java.util.Map.Entry<String, HelperWait>> coming = new ArrayList<>();
        for (final TaskHelpers.Helper helper : keeperFirst(recorded.helpers())) {
            if (!which.test(helper)) {
                continue;
            }
            // One that is still alive is not started again: every helper of a given name writes the
            // same pid file, so a second one would leave the first named by nothing and reapable by
            // nothing. Counted as started, because it is running - which is what the caller is
            // about to report.
            if (TaskLifecycle.alive(state.resolve(helper.name() + ".pid"))) {
                started++;
                continue;
            }
            if (McpWiring.HELPER.equals(helper.name())) {
                // Not from its recorded command: its daemon socket is opened again, which the
                // project's file may now refuse, and its key goes on its standard input.
                final String container = state.getFileName().toString();
                final String problem =
                        McpWiring.resume(
                                context,
                                container,
                                projectOf(container),
                                () -> new TaskSecrets(context).mcpKey(container),
                                starts::start);
                if (problem == null) {
                    started++;
                } else {
                    problems.add(problem);
                }
                continue;
            }
            List<String> command = helper.command();
            if (needsProcess(helper)) {
                if (process == null) {
                    problems.add(
                            "the " + helper.name() + " needs the task's process after its start");
                    continue;
                }
                // Every place the saved command names the earlier run's process.
                try {
                    command = process.rewrite(command);
                } catch (final IllegalArgumentException ex) {
                    problems.add(NO_PROCESS_START);
                    continue;
                }
            }
            if (TaskBuilds.HELPER.equals(helper.name())
                    || ContainerService.HELPER.equals(helper.name())) {
                // It follows a run, not a name: the earlier run's mark answers that it ended.
                final java.util.Optional<org.fuin.porelo.runtime.container.RunMark> run =
                        process == null ? java.util.Optional.empty() : process.mark();
                if (run.isEmpty()) {
                    problems.add("the " + helper.name() + " needs the task's run after its start");
                    continue;
                }
                command = withRun(command, run.get());
            }
            if (CredentialWiring.isBroker(helper.name())) {
                command = reusingToken(command);
            }
            try {
                // A scope of its own, as at the first start: a task resumed through the daemon must
                // not hand its helpers to the daemon's control group.
                final ProcessBuilder builder =
                        new ProcessBuilder(
                                        org.fuin.porelo.core.process.HelperScope.command(
                                                String.valueOf(state.getFileName()),
                                                helper.name(),
                                                command))
                                .redirectErrorStream(true)
                                .redirectOutput(
                                        ProcessBuilder.Redirect.appendTo(
                                                state.resolve(helper.name() + ".log").toFile()));
                builder.environment().putAll(helper.environment());
                HelperStarts.traced(helper.name(), builder);
                // Asked before the start: a helper of a run that ended is not started.
                if (process != null && process.ask() != RunAnswer.RUNS) {
                    problems.add(
                            "the container's process is no longer the task's; the "
                                    + helper.name()
                                    + " was not started");
                    continue;
                }
                final HelperWait wait = new HelperWait(starts.start(builder), context.limits());
                if (NetworkServices.KEEPER.equals(helper.name())) {
                    // Nothing else starts before the task's ports are held.
                    if (!came(helper.name(), wait, state, recorded, problems, own)) {
                        return started;
                    }
                    started++;
                    continue;
                }
                coming.add(java.util.Map.entry(helper.name(), wait));
            } catch (IOException ex) {
                problems.add("could not start the " + helper.name() + ": " + ex.getMessage());
                if (NetworkServices.KEEPER.equals(helper.name())) {
                    return started;
                }
            }
        }
        // Counted once each recorded its pid: a helper that was started and never came up left the
        // resume answering success for a task with no gate, and nothing that cleans up found it.
        // Before the container too, whose mount takes whatever is at the socket's path then.
        for (final java.util.Map.Entry<String, HelperWait> each : coming) {
            if (came(each.getKey(), each.getValue(), state, recorded, problems, own)) {
                started++;
            }
        }
        return started;
    }

    /** The helpers in their order, with what holds the task's ports before all others. */
    private static List<TaskHelpers.Helper> keeperFirst(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .sorted(
                        java.util.Comparator.comparing(
                                helper -> !NetworkServices.KEEPER.equals(helper.name())))
                .toList();
    }

    /** Whether a started helper came up; one that did not is ended, and why is said. */
    private boolean came(
            final String name,
            final HelperWait wait,
            final Path state,
            final TaskHelpers recorded,
            final List<String> problems,
            final List<ProcessHandle> own) {
        final Process begun = wait.helper();
        if (wait.recorded(state.resolve(name + ".pid"))) {
            own.add(begun.toHandle());
            return true;
        }
        final String taken =
                (NetworkServices.HELPER.equals(name)
                                        || NetworkServices.KEEPER.equals(name)
                                        || CredentialWiring.isBroker(name))
                                && !begun.isAlive()
                        ? NetworkServices.taken(
                                recorded.helpers(),
                                othersRunning(String.valueOf(state.getFileName())))
                        : null;
        final String failed = wait.failed("the " + name + " did not come up");
        // Signalled is not yet gone: the resume answers once it no longer runs, killed when it did
        // not go when asked.
        org.fuin.porelo.wire.HelperPid.end(
                begun.toHandle(),
                context.limits().machines(GateWiring.HELPER_GRACE),
                context.limits());
        problems.add(taken == null ? failed + "; see " + state.resolve(name + ".log") : taken);
        return false;
    }

    /**
     * Returns whether the project's image has been rebuilt since this task was created.
     *
     * <p>The task deliberately keeps the image it has - everything installed in the container since
     * it started would be lost otherwise, which is the opposite of what resuming is for. The
     * operator is told rather than upgraded, because only they know whether the difference matters.
     * A runtime without images of its own has no newer build to compare with, and nothing is said.
     *
     * @param container Container name.
     * @return The image name when it has drifted, otherwise {@code null}.
     */
    @Nullable String imageDrift(String container) {
        final java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> images =
                context.images();
        if (images.isEmpty()) {
            return null;
        }
        return context.containers()
                .imageOf(container)
                .flatMap(
                        image ->
                                images.get()
                                        .id(image[0])
                                        .filter(now -> !now.equals(image[1]))
                                        .map(now -> image[0]))
                .orElse(null);
    }

    /**
     * Opens again the MCP daemon socket of every task whose porelo-mcp still runs, as a restarted
     * {@code porelod} must: the one before closed them all, and each porelo-mcp connects to the
     * same path at its next call. One whose project allows it none now, or whose socket cannot be
     * opened, has its porelo-mcp stopped and its endpoint recorded as absent. One task's failure
     * leaves the others to be opened.
     *
     * @param opener Opens a socket, with the daemon's checks.
     * @return One line per task acted on, its name first.
     */
    List<String> reopenMcpSockets(McpDaemonSockets.Opener opener) {
        final List<Path> states;
        try (java.util.stream.Stream<Path> listed = Files.list(context.paths().xdg().runtime())) {
            states =
                    listed.filter(
                                    state ->
                                            Files.isRegularFile(
                                                    state.resolve(McpWiring.RECORD),
                                                    java.nio.file.LinkOption.NOFOLLOW_LINKS))
                            .sorted()
                            .toList();
        } catch (IOException ex) {
            // No runtime directory: no task runs.
            return List.of();
        }
        final List<String> lines = new ArrayList<>();
        for (final Path state : states) {
            final String container = state.getFileName().toString();
            try {
                final String line =
                        McpWiring.reopen(context, container, projectOf(container), opener);
                if (line != null) {
                    lines.add(container + ": " + line);
                }
            } catch (RuntimeException ex) {
                lines.add(
                        container
                                + ": its MCP daemon socket was not opened again: "
                                + ex.getMessage());
            }
        }
        return List.copyOf(lines);
    }

    /**
     * Says that a task's container was made for an earlier form of network, which nothing serves
     * any more, so it can never come back; its files stay.
     *
     * @param container The task.
     * @param known What its start recorded.
     * @param up Whether it runs now.
     * @return The refusal, or {@code null} for a task of today's form or one without a record,
     *     whose container its hooks refuse.
     */
    private @Nullable String earlierNetwork(
            final String container, final TaskHelpers known, final boolean up) {
        final org.fuin.porelo.wire.Sidecar sidecar = sidecar(container);
        final boolean today =
                sidecar == null || org.fuin.porelo.wire.Sidecar.NETWORK.equals(sidecar.network());
        return today
                        && !NetworkServices.withoutLookupPort(known.helpers())
                        && !NetworkServices.withoutBrokerPort(known.helpers())
                ? null
                : container
                        + " was made with an earlier form of its network, which this Porelo no"
                        + " longer serves, so it cannot run again; its work is still in the "
                        + (up ? "" : "stopped ")
                        + "container; take its files out with 'podman cp "
                        + container
                        + ":/workspace ./recovered' and start the task anew";
    }

    /** The class a task was started with; one that is not recorded is taken as one with a proxy. */
    private org.fuin.porelo.core.project.SecurityClass securityClass(final String container) {
        final org.fuin.porelo.wire.Sidecar sidecar = sidecar(container);
        return sidecar != null && "offline".equals(sidecar.securityClass())
                ? org.fuin.porelo.core.project.SecurityClass.OFFLINE
                : org.fuin.porelo.core.project.SecurityClass.GUARDED;
    }

    /**
     * Returns the project a task was started for, as its own records say, or {@code null} when none
     * is left.
     *
     * @param container The task.
     * @return The project's name, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    String projectOf(String container) {
        final org.fuin.porelo.wire.Sidecar sidecar = sidecar(container);
        return sidecar == null ? null : sidecar.project();
    }

    private org.fuin.porelo.wire.@Nullable Sidecar sidecar(final String container) {
        for (final java.nio.file.Path record :
                List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            final java.nio.file.Path file = record.resolve("sidecar.json");
            try {
                if (java.nio.file.Files.isRegularFile(file)) {
                    return org.fuin.porelo.wire.Sidecar.readFrom(file);
                }
            } catch (java.io.IOException | RuntimeException ex) {
                // An unreadable record says nothing; the next one may.
            }
        }
        return null;
    }
}
