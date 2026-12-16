package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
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
 * <p><strong>An offline project's messages never leave the machine</strong> (decided 2026-09-29):
 * what {@code setup} says the conversation reaches must be this machine's loopback, or the start is
 * refused. The rule is Porelo's; what a transport reaches is the transport's to say.
 */
public final class TaskConversations {

    private final TransportLifecycle lifecycle;

    private org.fuin.porelo.core.feature.FeatureLocks features =
            org.fuin.porelo.core.feature.FeatureLocks.system();

    private final PoreloContext context;

    /** Said at the start of a task that reads another task's work, which takes part in none. */
    static final String NO_CONVERSATION_FOR_A_READER =
            "a task that reads another task's work takes part in no conversation of its project";

    /** What a start exits with when a task cannot take part. */
    private static final int NOT_ENROLLED = 69;

    private int refusedWith = NOT_ENROLLED;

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
        return enroll(
                project,
                container,
                agent,
                steps,
                ReadingTasks.readsAnothersWork(context, container));
    }

    /**
     * Takes a task into its project's conversations, told whether it reads another task's work: a
     * new start says so before its record is written. Such a task is taken into none, and the start
     * goes on.
     *
     * @param project The task's project.
     * @param container The task.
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
            @Nullable String agent,
            StartSteps steps,
            boolean readsAnothersWork) {
        if (readsAnothersWork) {
            // Nothing it reads has been reviewed: none of it reaches a room or a peer.
            steps.noConversation(NO_CONVERSATION_FOR_A_READER);
            return null;
        }
        final java.util.function.Consumer<String> before =
                lifecycle.saying(line -> steps.waiting(StartStep.Step.CONVERSATION, line));
        try {
            return enrolling(project, container, agent, steps);
        } finally {
            lifecycle.saying(before);
        }
    }

    private @Nullable String enrolling(
            Project project, String container, @Nullable String agent, StartSteps steps) {
        // 'default' has no room as its normal case: a task there talks to nobody, whatever a file
        // of that name says and whatever this machine has. Said once, so nobody waits for a room.
        if (DefaultProject.is(project.name())) {
            steps.noConversation(DefaultProject.NO_ROOM);
            return null;
        }
        for (final String scheme : project.mail().conversations()) {
            final String without = noConversation(project, scheme);
            if (without != null) {
                steps.noConversation(without);
                continue;
            }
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
                    final boolean offline = project.securityClass() == SecurityClass.OFFLINE;
                    final TransportLifecycle.Conversation conversation =
                            lifecycle.setup(scheme, project.name(), settings, offline);
                    if (!conversation.admitted()) {
                        final String refusal = notAdmitted(scheme, conversation);
                        steps.failed(StartStep.Step.CONVERSATION, refusal);
                        return refusal;
                    }
                    if (project.securityClass() == SecurityClass.OFFLINE) {
                        final List<String> away =
                                conversation.reaches().stream()
                                        .filter(host -> !loopback(host))
                                        .toList();
                        if (!away.isEmpty()) {
                            final String refusal =
                                    "an offline project's messages never leave this machine, and its "
                                            + scheme
                                            + " conversation reaches "
                                            + String.join(", ", away)
                                            + "; give it a conversation on this machine's loopback";
                            steps.failed(StartStep.Step.CONVERSATION, refusal);
                            return refusal;
                        }
                    }
                    lifecycle.enrollHeld(
                            scheme, project.name(), container, agent, settings, offline);
                    steps.done(StartStep.Step.CONVERSATION);
                }
            } catch (org.fuin.porelo.core.process.CommandException ex) {
                steps.failed(StartStep.Step.CONVERSATION, ex.standardError());
                throw ex;
            } catch (TransportLifecycle.Refused ex) {
                steps.failed(StartStep.Step.CONVERSATION, ex.cause());
                refusedWith = ex.vaultShut() || ex.beingTakenOut() ? ex.code() : NOT_ENROLLED;
                return "the task cannot take part in the project's "
                        + scheme
                        + " conversation: "
                        + ex.getMessage();
            }
        }
        return null;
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
        boolean all = true;
        for (final String scheme : conversations(project)) {
            try {
                lifecycle.retire(scheme, project.name(), container, settings(project, scheme));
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
        }
        return all;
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
     * Takes a removed task out of its project's conversations.
     *
     * <p>Only the verified project can select the conversations to retire.
     *
     * @param context Where the projects are.
     * @param container The task.
     * @param project The task's project as its records name it, or {@code null} when they are gone.
     */
    public void retire(PoreloContext context, String container, @Nullable String project) {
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
                System.err.println(
                        "porelo: cannot retire "
                                + container
                                + " from its conversations: "
                                + ex.getMessage());
                return;
            }
        }
        final Project found = owner == null ? null : projectNamed(context, owner);
        if (found != null) retire(found, container, new PrintWriter(System.err, true));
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
        for (final String scheme : conversations(found)) {
            try {
                lifecycle.leave(scheme, found.name(), container, settings(found, scheme));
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
            if (summary.file() == null || DefaultProject.is(summary.name())) {
                continue;
            }
            // Each project on its own: one that cannot be read keeps no other from leaving.
            try {
                final Project project = projectNamed(context, summary.name());
                if (project == null) {
                    continue;
                }
                for (final String scheme : project.mail().conversations()) {
                    final Map<String, Object> settings;
                    try {
                        settings = settings(project, scheme);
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
                    lifecycle
                            .leaveEnded(
                                    scheme,
                                    project.name(),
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
        if (found == null
                || found.mail().conversations().stream()
                        .allMatch(
                                scheme -> {
                                    final String shown =
                                            lifecycle.displays(scheme, found.name()).get(container);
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
     * @param person Whom the account is for.
     * @param reset Whether to give an existing one a new password.
     * @return What the transport printed: {@code login} for an interface and {@code shown} for a
     *     terminal.
     * @throws TransportLifecycle.Refused If the project has no conversation, or the transport
     *     refused.
     */
    Map<?, ?> join(PoreloContext context, Project project, String person, boolean reset)
            throws TransportLifecycle.Refused {
        return join(context, project, person, reset, false);
    }

    /**
     * Lets a person into the project's conversation, asking for an access token instead of a
     * password when asked to.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing account new credentials.
     * @param token Whether the transport answers the access token in {@code secrets}, and no
     *     password anywhere.
     * @return What the transport printed.
     * @throws TransportLifecycle.Refused If the person has joined already or the transport refused.
     */
    Map<?, ?> join(
            PoreloContext context, Project project, String person, boolean reset, boolean token)
            throws TransportLifecycle.Refused {
        return join(context, project, person, reset, token, null);
    }

    /**
     * Lets a person into the project's conversation under the name the conversation shows for them.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing account new credentials.
     * @param token Whether the transport answers the access token in {@code secrets}, and no
     *     password anywhere.
     * @param display The name shown for the person, or {@code null} for the transport's own.
     * @return What the transport printed.
     * @throws TransportLifecycle.Refused If the person has joined already or the transport refused.
     */
    Map<?, ?> join(
            PoreloContext context,
            Project project,
            String person,
            boolean reset,
            boolean token,
            @Nullable String display)
            throws TransportLifecycle.Refused {
        talking(project);
        // Before setup, too: nobody else checks the person's name.
        TransportLifecycle.notAnAgent(person, display);
        TransportLifecycle.login(person);
        try {
            ProjectMembers.requireAdmitted(context, project.name(), person);
        } catch (final ProjectMembers.Withheld ex) {
            throw new TransportLifecycle.Refused(String.valueOf(ex.getMessage()), 69);
        }
        final String scheme = scheme(project);
        if (!reset && members(context, project).containsKey(person)) {
            throw new TransportLifecycle.Refused(
                    "'"
                            + person
                            + "' has joined "
                            + project.name()
                            + " already, as "
                            + members(context, project).get(person)
                            + "; --reset gives them a new password",
                    17);
        }
        final boolean offline = project.securityClass() == SecurityClass.OFFLINE;
        lifecycle.setup(scheme, project.name(), settings(project, scheme), offline);
        final Map<?, ?> said =
                lifecycle.join(
                        scheme,
                        project.name(),
                        person,
                        reset,
                        settings(project, scheme),
                        offline,
                        token,
                        display);
        final String user =
                said.get("login") instanceof Map<?, ?> login && login.get("user") != null
                        ? String.valueOf(login.get("user"))
                        : person;
        try {
            member(context, project, scheme, person, user);
        } catch (java.io.IOException ex) {
            // The account exists and the person has their login; only the list of who joined misses
            // them.
        }
        return said;
    }

    /**
     * Removes a listed person only after the transport succeeds.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param person Whom to remove.
     * @return What the transport removed or kept.
     * @throws Conversations.Refused If the person is absent or removal could not be completed.
     */
    Conversations.Removal part(PoreloContext context, Project project, String person)
            throws Conversations.Refused {
        try {
            talking(project);
        } catch (TransportLifecycle.Refused ex) {
            throw new Conversations.Refused(String.valueOf(ex.getMessage()), ex.code(), null);
        }
        if (!members(context, project).containsKey(person)) {
            throw new Conversations.Refused(
                    "'"
                            + person
                            + "' has not joined "
                            + project.name()
                            + "; 'porelo talk members "
                            + project.name()
                            + "' lists who has",
                    0,
                    null,
                    person);
        }
        final String scheme = scheme(project);
        final Map<?, ?> said;
        try {
            said =
                    lifecycle.part(
                            scheme,
                            project.name(),
                            person,
                            settings(project, scheme),
                            project.securityClass() == SecurityClass.OFFLINE);
        } catch (TransportLifecycle.Refused ex) {
            throw new Conversations.Refused(String.valueOf(ex.getMessage()), ex.code(), null);
        }
        final Conversations.Removal removed;
        if (said.get("removed") instanceof String user) {
            removed = new Conversations.Removal(user, false, "");
        } else if (said.get("kept") instanceof String user
                && said.get("why") instanceof String why) {
            removed = new Conversations.Removal(user, true, why);
        } else if (said.isEmpty()) {
            removed = new Conversations.Removal("", false, "");
        } else {
            throw new Conversations.Refused(
                    "the " + scheme + " transport answered part with no removal outcome", 76, null);
        }
        try {
            member(context, project, scheme, person, null);
        } catch (java.io.IOException ex) {
            throw new Conversations.Refused(
                    "the members of "
                            + project.name()
                            + " could not be recorded: "
                            + ex.getMessage(),
                    0,
                    null);
        }
        return removed;
    }

    private void member(
            PoreloContext context,
            Project project,
            String scheme,
            String person,
            @Nullable String user)
            throws java.io.IOException {
        final java.nio.file.Path file = membersFile(context, project, scheme);
        FileLocks.holding(
                file.resolveSibling("." + file.getFileName() + ".lock"),
                () -> {
                    // Join and part share the lock so neither can restore a member from an old
                    // list.
                    final Map<String, String> members =
                            new java.util.LinkedHashMap<>(members(context, project));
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
                                org.fuin.porelo.wire.Json.write(members),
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
     * @return Person to their account.
     */
    Map<String, String> heard(PoreloContext context, Project project) {
        if (project.mail().conversations().isEmpty()) {
            return Map.of();
        }
        return lifecycle.heard(scheme(project), project.name());
    }

    /**
     * Returns who has joined a project's conversation, by the name join was given.
     *
     * @param context Where the state is.
     * @param project The project.
     * @return Person to the account the transport made, empty when nobody joined or it has none.
     */
    Map<String, String> members(PoreloContext context, Project project) {
        if (project.mail().conversations().isEmpty()) {
            return Map.of();
        }
        final java.nio.file.Path file = membersFile(context, project, scheme(project));
        if (!java.nio.file.Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (org.fuin.porelo.wire.Json.parse(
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
     * @return The transport, the conversation and what it reaches, or {@code null} when it has none
     *     or it was never set up.
     */
    @Nullable Described describe(Project project) {
        if (project.mail().conversations().isEmpty()) {
            return null;
        }
        final String scheme = scheme(project);
        final TransportLifecycle.Conversation conversation =
                lifecycle.conversation(scheme, project.name());
        return new Described(
                scheme,
                conversation == null
                        ? new TransportLifecycle.Conversation("", List.of(), "", false, "", "")
                        : conversation,
                conversation != null);
    }

    /**
     * Sets a project's conversation up on this machine, or confirms it, without a task: so a
     * machine being bound to a project learns the name it goes by there, and whether it is let in
     * yet.
     *
     * @param project The project.
     * @return What it is now.
     * @throws TransportLifecycle.Refused If the project has no conversation, or the transport
     *     refused.
     */
    Described setUp(Project project) throws TransportLifecycle.Refused {
        talking(project);
        final String scheme = scheme(project);
        final TransportLifecycle.Conversation conversation =
                lifecycle.setup(
                        scheme,
                        project.name(),
                        settings(project, scheme),
                        project.securityClass() == SecurityClass.OFFLINE);
        return new Described(scheme, conversation, true);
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

    /**
     * Refuses a conversation for {@code default} before any transport runs, as a setting is
     * refused: whatever a file of that name says, it talks to nobody.
     *
     * @param project The project a conversation is asked for.
     * @throws TransportLifecycle.Refused For {@code default}, naming a project repository as the
     *     way.
     */
    private static void talking(Project project) throws TransportLifecycle.Refused {
        if (DefaultProject.is(project.name())) {
            throw new TransportLifecycle.Refused(DefaultProject.NO_CONVERSATION, 78);
        }
    }

    private static String scheme(Project project) throws IllegalStateException {
        if (project.mail().conversations().isEmpty()) {
            throw new IllegalStateException(
                    "'"
                            + project.name()
                            + "' has no conversation: no peer is reached"
                            + " through a transport's '<scheme>:' address");
        }
        return project.mail().conversations().iterator().next();
    }

    private static java.nio.file.Path membersFile(
            PoreloContext context, Project project, String scheme) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("members")
                .resolve(project.name() + ".json");
    }

    /**
     * Says why a project has no conversation by a transport: it gives it no settings, and no host
     * does. Its tasks start all the same, and the words name the step that ends it.
     *
     * @param project The project.
     * @param scheme The transport.
     * @return The words for the start, or {@code null} when the project has that conversation, or
     *     its settings are withheld for another reason, which is said where they are asked.
     */
    private @Nullable String noConversation(Project project, String scheme) {
        try {
            ProjectMembers.settings(context, project, scheme);
            return null;
        } catch (ProjectMembers.NoConversation ex) {
            return "No conversation: "
                    + project.name()
                    + " gives no settings to "
                    + scheme
                    + ", so this task's agents cannot talk to each other; it ends when a project"
                    + " admin names mail.transports."
                    + scheme
                    + " settings in project.yml and signs it";
        } catch (ProjectMembers.Withheld ex) {
            return null;
        }
    }

    /**
     * Returns the instance a person's credential for the project's conversation is held at, which
     * the transport names as {@code person} when asked its settings.
     *
     * @param project The project.
     * @return The transport at the instance, or {@code null} when it names none a credential can
     *     hold: it offers no settings, or the address is a gate on a socket, or not plain https, a
     *     gate's name or loopback http.
     * @throws TransportLifecycle.Refused If the project's settings are withheld, or the address is
     *     refused as an instance (code 64).
     */
    Credential.@Nullable Instance personInstance(Project project)
            throws TransportLifecycle.Refused {
        final String scheme = scheme(project);
        final TransportSettingsCheck.SettingsCheck said =
                lifecycle.settings(scheme, settings(project, scheme));
        final String address = said == null ? null : said.person();
        try {
            return address == null ? null : Credential.Instance.at(scheme, address);
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            throw new TransportLifecycle.Refused(
                    "the conversation's instance is none a credential can name: " + ex.getMessage(),
                    64);
        }
    }

    /** The project's conversations a task takes part in: one with no settings is none. */
    private List<String> conversations(Project project) {
        return project.mail().conversations().stream()
                .filter(scheme -> noConversation(project, scheme) == null)
                .toList();
    }

    private Map<String, Object> settings(Project project, String scheme)
            throws TransportLifecycle.Refused {
        try {
            return ProjectMembers.settings(context, project, scheme);
        } catch (ProjectMembers.Withheld ex) {
            throw new TransportLifecycle.Refused(String.valueOf(ex.getMessage()), 78);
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
