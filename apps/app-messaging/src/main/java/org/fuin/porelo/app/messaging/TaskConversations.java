package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.messaging.transport.JoinAnswer;
import org.fuin.porelo.contracts.messaging.transport.PartAnswer;
import org.fuin.porelo.contracts.messaging.transport.Where;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * Takes a task into its project's conversations when it starts, and out of them when it is removed.
 *
 * <p>For every transport a peer of the project reaches through the project's own conversation - a
 * {@code <scheme>:} address - the transport's {@code setup} is run (it keeps what exists) and then
 * its {@code enroll} for the task, <strong>before anything of the task exists</strong>: a task
 * whose messages could not reach anybody is refused as a credential nobody can reach is, not
 * discovered when its first message stalls.
 *
 * <p><strong>An offline project's messages never leave the machine</strong>: its tasks take part in
 * no conversation, and their start says so and goes on.
 */
public final class TaskConversations {

    private final TransportLifecycle lifecycle;

    private org.fuin.porelo.core.feature.FeatureLocks features =
            org.fuin.porelo.core.feature.FeatureLocks.system();

    private final PoreloContext context;

    /** Said at the start of a task that reads another task's work, which takes part in none. */
    static final String NO_CONVERSATION_FOR_A_READER =
            "a task that reads another task's work takes part in no conversation of its project";

    /** Said at the start of a task in an offline project, whatever conversation it names. */
    static final String OFFLINE =
            "no chat: an offline project's messages never leave this machine, so its tasks take part"
                    + " in none";

    /** Said at the start of a task whose start names no conversation. */
    static final String STANDALONE =
            "No conversation: the start named none, so the task works on its own";

    /** What a start exits with when a task cannot take part. */
    private static final int NOT_ENROLLED = 69;

    /** Beside a mailbox's record: why its task, which runs, is not in its conversation yet. */
    static final String OUTSIDE = "conversation-outside";

    private int refusedWith = NOT_ENROLLED;

    /** Whether the last refusal was a temporary one of the transport's own. */
    private boolean comesInLater;

    /**
     * Constructor.
     *
     * @param context Where the vault, the state and the adapters are.
     */
    public TaskConversations(PoreloContext context) {
        this.context = context;
        this.lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context)
                                .withFeatures(feature -> features.forRequest(feature)),
                        TransportDirectory.of(context.paths().messaging()));
    }

    /**
     * Uses other feature locks than the machine's, for a test.
     *
     * @param locks The feature locks.
     * @return This.
     */
    TaskConversations featuresAt(final org.fuin.porelo.core.feature.FeatureLocks locks) {
        this.features = locks;
        return this;
    }

    /**
     * Takes a task into its project's conversations.
     *
     * @param project The task's project.
     * @param container The task.
     * @return Why it cannot be, in a person's words, or {@code null} when it is in every one.
     */
    @Nullable
    public String enroll(Project project, String container) {
        return enroll(project, container, null, new StartSteps(step -> {}));
    }

    /**
     * Takes a task into its project's conversations, shown in each room by its agent's name.
     *
     * @param project The task's project.
     * @param container The task.
     * @param agent The task's agent: the one selected at a start, the recorded one on a resume;
     *     {@code null} where it has none, which shows it by its short name.
     * @param steps Where the start's steps are said.
     * @return Why it cannot be, in a person's words, or {@code null} when it is in every one. A
     *     task whose recorded parts read another task's work is taken into none.
     */
    @Nullable
    public String enroll(
            Project project, String container, @Nullable String agent, StartSteps steps) {
        final String outside =
                enroll(
                        project,
                        container,
                        TaskChats.of(context, project.name(), container),
                        agent,
                        steps,
                        ReadingTasks.readsAnothersWork(context, container));
        // One refused for now stays waiting whatever a later try meets, such as a vault that locks.
        if (outside == null || comesInLater || waits(container)) {
            outside(container, outside);
        }
        return outside;
    }

    /**
     * Says whether the transport refused the last {@link #enroll} only for now, so that the daemon
     * takes the task in by itself once the transport allows it.
     *
     * @return {@code true} after such a refusal.
     */
    public boolean comesInLater() {
        return comesInLater;
    }

    private boolean waits(final String container) {
        return Files.isRegularFile(
                new Mailbox(context.paths().messaging().mailbox(container))
                        .record()
                        .resolve(OUTSIDE));
    }

    /**
     * Forgets that a task waits to be taken into its conversation: it stopped, and its next start
     * takes it in. Asks no transport.
     *
     * @param container The task.
     */
    public void stopWaiting(final String container) {
        outside(container, null);
    }

    /** Keeps why a task is not in its conversation yet, or forgets it with {@code null}. */
    private void outside(final String container, final @Nullable String why) {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        final Path file = mailbox.record().resolve(OUTSIDE);
        try {
            if (why == null) {
                Files.deleteIfExists(file);
            } else if (mailbox.exists()) {
                TransportRoster.whole(file, why.strip().replaceAll("\\s+", " "));
            }
        } catch (IOException ex) {
            ProgramLog.failed(
                    "porelo: why "
                            + container
                            + " is not in its conversation could not be kept: "
                            + ex.getMessage(),
                    "why a task is not in its conversation could not be kept",
                    ex);
        }
    }

    /**
     * Returns why a mailbox's task is not in its conversation yet.
     *
     * @param mailbox The task's mailbox.
     * @return In a person's words, or "" when nothing says it is outside.
     */
    static String outside(final Mailbox mailbox) throws IOException {
        try {
            return Files.readString(mailbox.record().resolve(OUTSIDE), StandardCharsets.UTF_8)
                    .strip();
        } catch (NoSuchFileException ex) {
            return "";
        }
    }

    /**
     * Takes each task into its conversation whose start the transport refused for now, and forgets
     * the refusal of one that does not run any more: its next start takes it in.
     *
     * @param runs Whether a task runs, asked under its name's lock, which a start holds until it is
     *     over.
     * @param failed Told, by a key of its own, each task that still cannot come in, and why.
     * @return Each task that came in.
     */
    List<String> joinWaiting(
            final java.util.function.Predicate<String> runs,
            final java.util.function.BiConsumer<String, String> failed) {
        final List<String> joined = new java.util.ArrayList<>();
        for (final String container : waiting()) {
            try {
                final Project project = projectOf(context, container, null);
                if (project == null) {
                    continue;
                }
                final TaskProfile profile =
                        TaskProfile.readFrom(context.paths().tasks().containerState(container));
                // Under the name's lock a stop and a start take too: a stopped task never comes in.
                final java.util.Optional<String> asked =
                        new TaskReservations(context)
                                .mutate(
                                        container,
                                        () -> {
                                            if (!runs.test(container)) {
                                                outside(container, null);
                                                return java.util.Optional.<String>empty();
                                            }
                                            return java.util.Optional.of(
                                                    java.util.Objects.requireNonNullElse(
                                                            enroll(
                                                                    project,
                                                                    container,
                                                                    profile == null
                                                                            ? null
                                                                            : profile.agent(),
                                                                    new StartSteps(step -> {})),
                                                            ""));
                                        });
                if (asked.isEmpty()) {
                    continue;
                }
                final String why = asked.get();
                if (why.isEmpty()) {
                    joined.add(container);
                } else {
                    failed.accept(container + " in", container + " is not in its chat yet: " + why);
                }
            } catch (TaskReservations.ContainerNameTaken ex) {
                // A start of it runs, and takes it in itself.
            } catch (IOException ex) {
                failed.accept(
                        container + " in",
                        container + " is not in its chat yet: " + ex.getMessage());
            } catch (RuntimeException ex) {
                // Its words are not passed on: a process's output may quote what it was lent.
                failed.accept(
                        container + " in",
                        container + " is not in its chat yet: the transport could not be run");
            }
        }
        return joined;
    }

    /** The tasks whose start the transport refused for now. */
    private List<String> waiting() {
        final Path mailboxes = context.paths().messaging().mailboxes();
        if (!Files.isDirectory(mailboxes)) {
            return List.of();
        }
        final List<String> waiting = new java.util.ArrayList<>();
        try (var each = Files.newDirectoryStream(mailboxes)) {
            for (final Path mailbox : each) {
                if (!outside(new Mailbox(mailbox)).isEmpty()) {
                    waiting.add(mailbox.getFileName().toString());
                }
            }
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        return waiting;
    }

    /**
     * Takes a task into its project's conversations, told whether it reads another task's work: a
     * new start says so before its record is written. Such a task is taken into none, and the start
     * goes on.
     *
     * @param project The task's project.
     * @param container The task.
     * @param chat The conversation its start names, or {@code null} for a standalone task.
     * @param agent The task's agent, or {@code null}.
     * @param steps Where the start's steps are said.
     * @param readsAnothersWork Whether the task's parts read another task's work.
     * @return Why it cannot be, in a person's words, or {@code null} when it is in every one it
     *     takes part in.
     */
    @Nullable
    public String enroll(
            Project project,
            String container,
            @Nullable Chat chat,
            @Nullable String agent,
            StartSteps steps,
            boolean readsAnothersWork) {
        comesInLater = false;
        if (readsAnothersWork) {
            // Nothing it reads has been reviewed: none of it reaches a room or a peer.
            steps.noConversation(NO_CONVERSATION_FOR_A_READER);
            return null;
        }
        if (chat == null) {
            steps.noConversation(STANDALONE);
            return null;
        }
        if (project.securityClass() == SecurityClass.OFFLINE) {
            // A plan names a chat for every task of it: refusing here would start none of them.
            steps.noConversation(OFFLINE);
            return null;
        }
        final java.util.function.Consumer<String> before =
                lifecycle.saying(line -> steps.waiting(StartStep.Step.CONVERSATION, line));
        try {
            return enrolling(project, chat, container, agent, steps);
        } finally {
            lifecycle.saying(before);
        }
    }

    private @Nullable String enrolling(
            Project project,
            Chat chat,
            String container,
            @Nullable String agent,
            StartSteps steps) {
        final String refused = refusal(project);
        if (refused != null) {
            steps.failed(StartStep.Step.CONVERSATION, refused);
            return refused;
        }
        for (final String scheme : schemes(project)) {
            steps.conversation(scheme);
            final java.nio.file.Path adapter =
                    TransportDirectory.of(context.paths().messaging()).find(scheme);
            final String waitsOn =
                    adapter == null
                            ? ""
                            : TransportDescription.of(context.runner(), adapter, context.limits())
                                    .waitsOn();
            steps.waiting(
                    StartStep.Step.CONVERSATION,
                    waitsOn.isEmpty() ? "the " + scheme + " transport" : waitsOn);
            try {
                final Map<String, Object> settings = settings(project, scheme);
                // Held from before the setup until the task is enrolled: a removal of what the
                // conversation needs would otherwise end between them.
                try (TransportLifecycle.FeatureHeld _ = lifecycle.featureHeld(scheme, settings)) {
                    final TransportLifecycle.Conversation conversation =
                            lifecycle.setup(scheme, chat, settings, false);
                    if (!conversation.admitted()) {
                        final String refusal = notAdmitted(scheme, conversation);
                        steps.failed(StartStep.Step.CONVERSATION, refusal);
                        return refusal;
                    }
                    lifecycle.enrollHeld(scheme, chat, container, agent, settings);
                    steps.done(StartStep.Step.CONVERSATION);
                }
            } catch (org.fuin.porelo.core.process.CommandException ex) {
                steps.canceledBy(ex);
                steps.failed(StartStep.Step.CONVERSATION, ex.standardError());
                throw ex;
            } catch (TransportLifecycle.Refused ex) {
                steps.failed(StartStep.Step.CONVERSATION, ex.cause());
                refusedWith = ex.vaultShut() || ex.beingTakenOut() ? ex.code() : NOT_ENROLLED;
                comesInLater = ex.code() == TransportSend.TEMPORARY && !ex.beingTakenOut();
                return "the task cannot take part in the project's "
                        + scheme
                        + " conversation: "
                        + ex.getMessage();
            }
        }
        return null;
    }

    /**
     * Says why no task of a project can take part in a conversation on this machine, asked before
     * anything of a start is made.
     *
     * @param project The project.
     * @return In a person's words, or {@code null} when a transport keeps conversations for it.
     */
    public @Nullable String refusal(final Project project) {
        if (project.securityClass() == SecurityClass.OFFLINE) {
            return null;
        }
        final TransportDirectory transports = TransportDirectory.of(context.paths().messaging());
        final java.util.Set<String> named = project.mail().conversations();
        if (named.isEmpty()) {
            final List<String> installed = installed();
            if (installed.isEmpty()) {
                return "no installed transport keeps conversations, so the task cannot take part in"
                        + " one: install one on this machine, or start the task"
                        + " without --conversation";
            }
            if (installed.size() > 1) {
                return "more than one installed transport keeps conversations ("
                        + String.join(", ", installed)
                        + "): name the one "
                        + project.name()
                        + " uses under mail.transports";
            }
            return null;
        }
        for (final String scheme : named) {
            final java.nio.file.Path adapter = transports.find(scheme);
            if (adapter == null) {
                return "no '" + scheme + "' transport is installed on this machine";
            }
            if (!TransportDescription.of(context.runner(), adapter, context.limits())
                    .takes(TransportConversations.CONVERSATIONS)) {
                return "the installed "
                        + scheme
                        + " transport does not keep conversations apart: install a newer one, or"
                        + " start the task without --conversation";
            }
        }
        return null;
    }

    /**
     * Says why this machine has no transport for a project's conversations, without running the one
     * the project names.
     *
     * @param project The project.
     * @return In a person's words, or {@code null} when its transport is installed.
     */
    @Nullable String untransported(final Project project) {
        final TransportDirectory transports = TransportDirectory.of(context.paths().messaging());
        final List<String> schemes = schemes(project);
        return schemes.isEmpty()
                        || schemes.stream().anyMatch(scheme -> transports.find(scheme) == null)
                ? refusal(project)
                : null;
    }

    private List<String> installed() {
        return TaskChats.installed(
                context.runner(),
                TransportDirectory.of(context.paths().messaging()),
                context.limits());
    }

    /**
     * Returns the conversations of a project this machine keeps something of.
     *
     * @param project The project.
     * @return Them, empty when no task of it was started into one.
     */
    public List<Chat> chats(final Project project) {
        final List<String> schemes = schemes(project);
        return schemes.isEmpty() ? List.of() : lifecycle.chats(schemes.getFirst(), project.name());
    }

    /** The transports a project's conversations are on. */
    private List<String> schemes(final Project project) {
        return TaskChats.schemes(context, project);
    }

    /**
     * Returns what a start exits with when {@link #enroll} refused it.
     *
     * @return 77 when the vault could not lend what a transport borrows; 75 when a part of the
     *     installation a conversation needs is being taken out; 69 otherwise.
     */
    public int refusedWith() {
        return refusedWith;
    }

    /**
     * Takes a task out of its project's conversations. Never stops the removal: what cannot be done
     * is said.
     *
     * @param project The task's project.
     * @param container The task.
     * @param err Where a failure is said.
     * @return Whether every conversation took it out.
     */
    public boolean retire(Project project, String container, PrintWriter err) {
        return retire(project, container, err, false);
    }

    /**
     * Takes a task out of its project's conversations, and where it was removed, closes each one no
     * task holds a name in any more, and each whose close the transport could not do before.
     */
    boolean retire(Project project, String container, PrintWriter err, boolean removed) {
        boolean all = true;
        for (final String scheme : schemes(project)) {
            final java.util.Set<Chat> ending = new java.util.LinkedHashSet<>();
            try {
                final Chat chat = enrolledIn(scheme, project.name(), container);
                if (removed) {
                    ending.addAll(closing(project, scheme, err));
                }
                if (chat != null) {
                    lifecycle.retire(scheme, chat, container, leaving(project, scheme));
                    if (removed) {
                        ending.add(chat);
                    }
                }
            } catch (TransportLifecycle.Refused ex) {
                all = false;
                // Its secrets stay in the vault, so the account can still be retired: nothing is
                // lost that a transport which answers again could not finish.
                err.println(
                        "porelo: "
                                + container
                                + " is removed, and its account in the "
                                + scheme
                                + " conversation is not: "
                                + ex.getMessage());
                err.flush();
            }
            for (final Chat chat : ending) {
                close(project, scheme, chat, container, err);
            }
        }
        return all;
    }

    /**
     * Returns the conversations of a project whose close is still to be done, saying loudly when
     * the record of them cannot be read: such a close is never dropped unsaid.
     */
    private List<Chat> closing(Project project, String scheme, PrintWriter err) {
        try {
            return lifecycle.closing(scheme, project.name());
        } catch (TransportLifecycle.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return List.of();
        }
    }

    /**
     * Closes a conversation no task holds a name in any more. Never stops the removal: a close the
     * transport refused is said, and one it could not do yet is tried again at the next removal.
     */
    private void close(
            Project project, String scheme, Chat chat, String container, PrintWriter err) {
        try {
            lifecycle.close(scheme, chat, container, leaving(project, scheme));
        } catch (TransportLifecycle.Refused ex) {
            err.println(
                    "porelo: "
                            + container
                            + " is removed, and the "
                            + chat
                            + " it was the last task of is not closed: "
                            + ex.getMessage()
                            + (ex.code() == 75
                                    ? "; it is tried again at the next removal of a task of "
                                            + project.name()
                                    : ""));
            err.flush();
        } catch (RuntimeException ex) {
            // Its words are not shown, since a process's output may quote what it was lent.
            err.println(
                    "porelo: "
                            + container
                            + " is removed, and the "
                            + chat
                            + " it was the last task of is not closed: the transport could not be"
                            + " run");
            err.flush();
        }
    }

    /**
     * Takes a removed task out of its project's conversations, finding the project by the task's
     * name.
     *
     * @param context Where the projects are.
     * @param container The task.
     */
    void retire(PoreloContext context, String container) {
        retire(context, container, null);
    }

    /**
     * Takes a removed task out of its project's conversations, and closes each it was the last task
     * of.
     *
     * <p>Only the verified project can select the conversations to retire.
     *
     * @param context Where the projects are.
     * @param container The task.
     * @param project The task's project as its records name it, or {@code null} when they are gone.
     */
    public void retire(PoreloContext context, String container, @Nullable String project) {
        outside(container, null);
        final var selected = TaskRecipients.lookup(context, container, project);
        String owner =
                selected instanceof TaskIdentities.Found found ? found.identity().project() : null;
        if (selected instanceof TaskIdentities.Refused refused) {
            try {
                final TaskReservations reservations = new TaskReservations(context);
                final TaskReservations.Owner retained =
                        switch (refused.reason()) {
                            case MISSING -> reservations.owner(container);
                            case MISSING_RECORD -> reservations.unmade(container);
                            default -> null;
                        };
                if (retained != null && (project == null || project.equals(retained.project()))) {
                    owner = retained.project();
                }
            } catch (java.io.IOException | RuntimeException ex) {
                ProgramLog.failed(
                        "porelo: cannot retire "
                                + container
                                + " from its conversations: "
                                + ex.getMessage(),
                        "a task could not be retired from its conversations",
                        ex);
                return;
            }
        }
        final Project found = owner == null ? null : projectNamed(context, owner);
        if (found != null)
            retire(
                    found,
                    container,
                    ProgramLog.writer("a removed task did not leave a conversation as it should"),
                    true);
    }

    /**
     * Takes a stopped task out of its project's rooms where its next start brings it back. Never
     * stops the stop: what cannot be done is said.
     *
     * @param context Where the projects are.
     * @param container The task.
     * @param project The task's project as its records name it, or {@code null} when they do not.
     * @param err Where a failure is said.
     */
    public void leave(
            PoreloContext context, String container, @Nullable String project, PrintWriter err) {
        final Project found = projectOf(context, container, project);
        if (found == null) {
            return;
        }
        for (final String scheme : schemes(found)) {
            try {
                final Chat chat = enrolledIn(scheme, found.name(), container);
                if (chat != null) {
                    lifecycle.leave(scheme, chat, container, settings(found, scheme));
                }
            } catch (TransportLifecycle.Refused ex) {
                err.println(
                        "porelo: "
                                + container
                                + " is stopped, and is still in the "
                                + scheme
                                + " conversation: "
                                + ex.getMessage());
                err.flush();
            } catch (RuntimeException ex) {
                // The container has stopped: no failure of the transport undoes that. Its words are
                // not shown, since a process's output may quote what it was lent.
                err.println(
                        "porelo: "
                                + container
                                + " is stopped, and is still in the "
                                + scheme
                                + " conversation: the transport could not be run");
                err.flush();
            }
        }
    }

    /** Returns the conversation a task is in: as its enroll recorded it, else as its start did. */
    private @Nullable Chat enrolledIn(
            final String scheme, final String project, final String container) {
        final Chat enrolled = lifecycle.enrolledIn(scheme, project, container);
        return enrolled != null ? enrolled : TaskChats.of(context, project, container);
    }

    /**
     * Has every task enrolled in a project's conversation that is not here any more leave it, as a
     * stopped task does: its container ended without a stop.
     *
     * @param context Where the projects are.
     * @param here Whether a task is here still: it runs, or a start of it has not finished.
     * @param failed Told, by a key of its own, each task and conversation the transport could not
     *     take it out of now, in a sentence that says why.
     * @return Each task that left, with the conversation it left, as {@code task scheme}.
     */
    List<String> sweep(
            PoreloContext context,
            java.util.function.Predicate<String> here,
            java.util.function.BiConsumer<String, String> failed) {
        final List<String> left = new java.util.ArrayList<>();
        for (final ProjectSummary summary : new ProjectInventory(context).projects()) {
            if (summary.file() == null) {
                continue;
            }
            // Each project on its own: one that cannot be read keeps no other from leaving.
            try {
                final Project project = projectNamed(context, summary.name());
                if (project == null) {
                    continue;
                }
                for (final String scheme : schemes(project)) {
                    final Map<String, Object> settings;
                    try {
                        settings = leaving(project, scheme);
                    } catch (TransportLifecycle.Refused ex) {
                        failed.accept(
                                project.name() + " " + scheme,
                                "the ended tasks of "
                                        + project.name()
                                        + " stay in its "
                                        + scheme
                                        + " conversation: "
                                        + ex.getMessage());
                        continue;
                    }
                    for (final Chat chat : lifecycle.chats(scheme, project.name())) {
                        lifecycle
                                .leaveEnded(
                                        scheme,
                                        chat,
                                        settings,
                                        here,
                                        (task, why) ->
                                                failed.accept(
                                                        task + " " + scheme,
                                                        task
                                                                + " ended and is still in the "
                                                                + scheme
                                                                + " conversation: "
                                                                + why))
                                .forEach(task -> left.add(task + " " + scheme));
                    }
                }
            } catch (RuntimeException ex) {
                failed.accept(
                        summary.name(),
                        "the ended tasks of "
                                + summary.name()
                                + " were not looked at: "
                                + ex.getMessage());
            }
        }
        return left;
    }

    /**
     * Takes a task a resume brought back into its project's rooms, where one holds no name for it
     * yet; a task every room has a name for is left as it is, and no transport is asked.
     *
     * @param context Where the projects are.
     * @param container The task.
     * @param project The task's project as its records name it, or {@code null} when they do not.
     * @param agent The task's agent as its start recorded it, or {@code null}.
     * @param err Where what could not be done is said; the resume goes on either way.
     */
    public void rejoin(
            PoreloContext context,
            String container,
            @Nullable String project,
            @Nullable String agent,
            PrintWriter err) {
        if (ReadingTasks.readsAnothersWork(context, container)) {
            // A task that reads another task's work is in no room, and no transport is asked.
            return;
        }
        final Project found = projectOf(context, container, project);
        // A room that holds the task under the agent's form it gave before is asked again, so the
        // task takes its own name there.
        final Chat chat = found == null ? null : TaskChats.of(context, found.name(), container);
        if (found == null
                || chat == null
                || schemes(found).stream()
                        .allMatch(
                                scheme -> {
                                    final String shown =
                                            lifecycle.displays(scheme, chat).get(container);
                                    return shown != null
                                            && !TransportLifecycle.earlierForm(
                                                    TaskRecipients.task(
                                                            context, container, found.name()),
                                                    agent,
                                                    shown);
                                })) {
            return;
        }
        try {
            final String outside = enroll(found, container, agent, new StartSteps(step -> {}));
            if (outside != null) {
                err.println("porelo: " + outside);
                err.flush();
            }
        } catch (RuntimeException ex) {
            // Back all the same: its workspace is in it, and the next start enrolls it again.
            err.println("porelo: " + container + " is back outside its room: " + ex.getMessage());
            err.flush();
        }
    }

    /** Finds a conversation's project only after verifying its task's ownership. */
    private static @Nullable Project projectOf(
            PoreloContext context, String container, @Nullable String project) {
        final TaskIdentity identity = TaskRecipients.identity(context, container, project);
        if (identity == null) {
            return null;
        }
        return projectNamed(context, identity.project());
    }

    private static @Nullable Project projectNamed(PoreloContext context, String project) {
        final java.util.Optional<ProjectSummary> summary =
                new ProjectInventory(context)
                        .projects().stream()
                                .filter(each -> each.file() != null)
                                .filter(each -> each.name().equals(project))
                                .findFirst();
        if (summary.isEmpty()) {
            return null;
        }
        try {
            return GateSupport.project(
                    context.projectReader(),
                    java.nio.file.Path.of(
                            java.util.Objects.requireNonNull(
                                    summary.get().file(), "filtered for a file above")));
        } catch (RuntimeException ex) {
            // A project file that cannot be read any more: its conversations cannot be named
            // either.
            return null;
        }
    }

    /**
     * Lets a person into a project's conversation, and returns what they are shown - once: nothing
     * of it but who joined as whom is kept.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param chat The conversation.
     * @param person Whom the account is for.
     * @return What the transport printed: {@code where}, {@code user}, {@code room} and {@code
     *     shown}.
     * @throws TransportLifecycle.Refused If the project has no conversation, the person has joined
     *     already, or the transport refused.
     */
    Map<?, ?> join(PoreloContext context, Project project, Chat chat, String person)
            throws TransportLifecycle.Refused {
        ofProject(project, chat);
        // Before setup, too: nobody else checks the person's name.
        TransportLifecycle.notAnAgent(person);
        TransportLifecycle.login(person);
        try {
            ProjectMembers.requireAdmitted(context, project.name(), person);
        } catch (final ProjectMembers.Withheld ex) {
            throw new TransportLifecycle.Refused(String.valueOf(ex.getMessage()), 69);
        }
        kept(project);
        final String scheme = scheme(project);
        if (members(context, project, chat).containsKey(person)) {
            throw new TransportLifecycle.Refused(
                    "'"
                            + person
                            + "' has joined "
                            + chat
                            + " already, as "
                            + members(context, project, chat).get(person),
                    17);
        }
        final boolean offline = project.securityClass() == SecurityClass.OFFLINE;
        lifecycle.setup(scheme, chat, settings(project, scheme), offline);
        final Map<?, ?> said = lifecycle.join(scheme, chat, person, settings(project, scheme));
        final Map<String, String> login = joinLogin(said);
        if (login == null) {
            throw new TransportLifecycle.Refused(
                    "the "
                            + scheme
                            + " transport answered join without a user, a room and the server"
                            + " they are on"
                            + AnswerMembers.wrongType(JoinAnswer.read(said))
                                    .map(why -> ": " + why)
                                    .orElse("")
                            + "; nobody was listed",
                    76);
        }
        final String user = java.util.Objects.requireNonNull(login.get("user"), "checked above");
        try {
            member(context, project, chat, scheme, person, user);
        } catch (java.io.IOException ex) {
            // The account exists and the person has their login; only the list of who joined misses
            // them.
        }
        return said;
    }

    /**
     * The login a transport's answer to a join names: its non-blank {@code user} and {@code room},
     * the {@code homeserver} its {@code where} names and, for a server on this machine's loopback,
     * that server's {@code port}, which a client elsewhere forwards.
     *
     * @param said What the transport answered.
     * @return {@code homeserver}, {@code port} when on the loopback, {@code user} and {@code room};
     *     {@code null} when the answer lacks any of them, or names a port no server listens on.
     */
    public static @Nullable Map<String, String> joinLogin(final Map<?, ?> said) {
        final JoinAnswer answer = JoinAnswer.read(said).value();
        if (answer == null || answer.user().isBlank() || answer.room().isBlank()) {
            return null;
        }
        final Where where = answer.where();
        final Map<String, String> login = new java.util.LinkedHashMap<>();
        login.put("homeserver", where.homeserver());
        if (Boolean.TRUE.equals(where.loopback())) {
            final Long port = where.port();
            if (port == null || port < 1 || port > 65_535) {
                return null;
            }
            login.put("port", String.valueOf(port));
        }
        login.put("user", answer.user());
        login.put("room", answer.room());
        return login;
    }

    /**
     * Removes a listed person only after the transport succeeds.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param chat The conversation.
     * @param person Whom to remove.
     * @return What the transport removed.
     * @throws Conversations.Refused If the person is absent or removal could not be completed.
     */
    Conversations.Removal part(PoreloContext context, Project project, Chat chat, String person)
            throws Conversations.Refused {
        final boolean joined;
        try {
            ofProject(project, chat);
            joined = members(context, project, chat).containsKey(person);
            if (joined || schemes(project).isEmpty()) {
                kept(project);
            }
        } catch (TransportLifecycle.Refused ex) {
            throw new Conversations.Refused(String.valueOf(ex.getMessage()), ex.code(), null);
        }
        if (!joined) {
            throw new Conversations.Refused(
                    "'"
                            + person
                            + "' has not joined "
                            + chat
                            + "; 'porelo talk members --project "
                            + chat.project()
                            + " --conversation "
                            + chat.name()
                            + "' lists who has",
                    0,
                    null,
                    person);
        }
        final String scheme = scheme(project);
        final Map<?, ?> said;
        try {
            said = lifecycle.part(scheme, chat, person, leaving(project, scheme));
        } catch (TransportLifecycle.Refused ex) {
            throw new Conversations.Refused(String.valueOf(ex.getMessage()), ex.code(), null);
        }
        final Conversations.Removal removed;
        final Reading<PartAnswer> reading = PartAnswer.read(said);
        final PartAnswer answer = reading.value();
        final String user = answer == null ? null : answer.removed();
        if (user != null) {
            removed = new Conversations.Removal(user);
        } else if (said.isEmpty()) {
            removed = new Conversations.Removal("");
        } else {
            throw new Conversations.Refused(
                    "the "
                            + scheme
                            + " transport answered part with no removal outcome"
                            + AnswerMembers.wrongType(reading).map(why -> ": " + why).orElse(""),
                    76,
                    null);
        }
        try {
            member(context, project, chat, scheme, person, null);
        } catch (java.io.IOException ex) {
            throw new Conversations.Refused(
                    "the members of " + chat + " could not be recorded: " + ex.getMessage(),
                    0,
                    null);
        }
        return removed;
    }

    private void member(
            PoreloContext context,
            Project project,
            Chat chat,
            String scheme,
            String person,
            @Nullable String user)
            throws java.io.IOException {
        final java.nio.file.Path file = membersFile(context, chat, scheme);
        FileLocks.holding(
                file.resolveSibling("." + file.getFileName() + ".lock"),
                () -> {
                    // Join and part share the lock so neither can restore a member from an old
                    // list.
                    final Map<String, String> members =
                            new java.util.LinkedHashMap<>(members(context, project, chat));
                    if (user == null) {
                        members.remove(person);
                    } else {
                        members.put(person, user);
                    }
                    final java.nio.file.Path staged =
                            java.nio.file.Files.createTempFile(
                                    file.getParent(), "." + file.getFileName(), ".tmp");
                    try {
                        java.nio.file.Files.writeString(
                                staged,
                                org.fuin.porelo.contracts.base.Json.write(members),
                                java.nio.charset.StandardCharsets.UTF_8);
                        java.nio.file.Files.move(
                                staged,
                                file,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        java.nio.file.Files.deleteIfExists(staged);
                    }
                    return Boolean.TRUE;
                });
    }

    /**
     * Returns who is heard in a project's conversation: admitted joins and each admitted person of
     * the project's members taken by their host account.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param chat The conversation.
     * @return Person to their account.
     */
    Map<String, String> heard(PoreloContext context, Project project, Chat chat) {
        final List<String> schemes = schemes(project);
        return schemes.isEmpty() ? Map.of() : lifecycle.heard(schemes.getFirst(), chat);
    }

    /**
     * Returns who has joined a project's conversation, by the name join was given.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param chat The conversation.
     * @return Person to the account the transport made, empty when nobody joined or it has none.
     */
    Map<String, String> members(PoreloContext context, Project project, Chat chat) {
        final List<String> schemes = schemes(project);
        if (schemes.isEmpty()) {
            return Map.of();
        }
        final java.nio.file.Path file = membersFile(context, chat, schemes.getFirst());
        if (!java.nio.file.Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (org.fuin.porelo.contracts.base.Json.parse(
                            java.nio.file.Files.readString(
                                    file, java.nio.charset.StandardCharsets.UTF_8))
                    instanceof Map<?, ?> read) {
                final Map<String, String> members = new java.util.LinkedHashMap<>();
                read.forEach((who, user) -> members.put(String.valueOf(who), String.valueOf(user)));
                return members;
            }
        } catch (java.io.IOException | RuntimeException ex) {
            // Unreadable: nobody is listed; the accounts themselves are the transport's.
        }
        return Map.of();
    }

    /**
     * Returns the project's conversation as {@code setup} described it last.
     *
     * @param project The project.
     * @param chat The conversation.
     * @return The transport, the conversation and what it reaches, or {@code null} when it has none
     *     or it was never set up.
     */
    @Nullable Described describe(Project project, Chat chat) {
        final List<String> schemes = schemes(project);
        if (schemes.isEmpty()) {
            return null;
        }
        final String scheme = schemes.getFirst();
        final TransportLifecycle.Conversation conversation = lifecycle.conversation(scheme, chat);
        return new Described(
                scheme,
                conversation == null
                        ? new TransportLifecycle.Conversation("", List.of(), "", false, "", "")
                        : conversation,
                conversation != null);
    }

    /**
     * Says why a task cannot take part while this machine is not let into the conversation.
     *
     * @param scheme The transport.
     * @param conversation What setup said.
     * @return In a person's words.
     */
    static String notAdmitted(String scheme, TransportLifecycle.Conversation conversation) {
        return "this machine is not in the project's "
                + scheme
                + " conversation yet: a person there lets its account"
                + (conversation.address().isEmpty() ? "" : " " + conversation.address())
                + " in"
                + (conversation.room().isEmpty() ? "" : " to " + conversation.room())
                + ", and the next task start takes it up";
    }

    /**
     * A project's conversation, as an interface is told of it.
     *
     * @param transport The transport it is on.
     * @param said What {@code setup} said of it last, empty before it ran.
     * @param setUp Whether it was set up on this machine.
     */
    record Described(String transport, TransportLifecycle.Conversation said, boolean setUp) {

        String conversation() {
            return said.conversation();
        }

        List<String> reaches() {
            return said.reaches();
        }
    }

    /** Refuses a conversation of another project. */
    private static void ofProject(Project project, Chat chat) throws TransportLifecycle.Refused {
        if (!project.name().equals(chat.project())) {
            throw new TransportLifecycle.Refused(chat + " is none of " + project.name(), 64);
        }
    }

    /**
     * Refuses a project this machine has no transport for. It runs the transport's describe, so it
     * is asked only once the person is checked.
     */
    private void kept(Project project) throws TransportLifecycle.Refused {
        final String refused = refusal(project);
        if (refused != null) {
            throw new TransportLifecycle.Refused(refused, NOT_ENROLLED);
        }
    }

    private String scheme(Project project) throws IllegalStateException {
        final List<String> schemes = schemes(project);
        if (schemes.isEmpty()) {
            throw new IllegalStateException(
                    "no installed transport keeps conversations for '" + project.name() + "'");
        }
        return schemes.getFirst();
    }

    private static java.nio.file.Path membersFile(PoreloContext context, Chat chat, String scheme) {
        return chat.file(
                context.paths()
                        .xdg()
                        .state()
                        .resolve("transport")
                        .resolve(scheme)
                        .resolve("members"));
    }

    private Map<String, Object> settings(Project project, String scheme)
            throws TransportLifecycle.Refused {
        try {
            return TaskChats.settings(context, project, scheme);
        } catch (ProjectMembers.Withheld ex) {
            throw new TransportLifecycle.Refused(String.valueOf(ex.getMessage()), 78);
        }
    }

    /** As {@link #settings}, to take something down: a file's declared settings refuse nothing. */
    private Map<String, Object> leaving(Project project, String scheme)
            throws TransportLifecycle.Refused {
        try {
            return TaskChats.leaving(context, project, scheme);
        } catch (ProjectMembers.Withheld ex) {
            throw new TransportLifecycle.Refused(String.valueOf(ex.getMessage()), 78);
        }
    }

    /**
     * Returns whether a reach is on this machine: its loopback, or a Unix socket named by its plain
     * absolute path, which only a process of this machine opens.
     *
     * @param reach As the transport said it.
     * @return Whether it stays on this machine.
     */
    public static boolean onThisMachine(String reach) {
        return loopback(reach) || socket(reach);
    }

    /** A Unix socket by its plain absolute path, as the fence judges one; anything else is not. */
    private static boolean socket(final String reach) {
        try {
            return TransportFence.socket(reach);
        } catch (final IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Returns whether a host is this machine's loopback.
     *
     * @param host As the transport said it.
     * @return true for {@code 127.0.0.1}, {@code ::1}, {@code [::1]} and {@code localhost}, with or
     *     without a port.
     */
    public static boolean loopback(String host) {
        return loopbackHost(host) != null;
    }

    /**
     * Returns the loopback host a reach names, without its brackets and port.
     *
     * @param reach As the transport said it.
     * @return {@code 127.0.0.1}, {@code ::1} or {@code localhost}; {@code null} for any other host,
     *     and for a bracketed one followed by anything but a port.
     */
    public static @Nullable String loopbackHost(String reach) {
        final String bare;
        if (reach.startsWith("[")) {
            final int close = reach.indexOf(']');
            // "[localhost].example.org" is another host: only a port may follow the bracket.
            if (close < 0 || !reach.substring(close + 1).matches("(:[0-9]+)?")) {
                return null;
            }
            bare = reach.substring(1, close);
        } else {
            bare =
                    reach.contains(":") && reach.indexOf(':') == reach.lastIndexOf(':')
                            ? reach.substring(0, reach.indexOf(':'))
                            : reach;
        }
        return "127.0.0.1".equals(bare) || "::1".equals(bare) || "localhost".equals(bare)
                ? bare
                : null;
    }
}
