package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/** Resolves what a mailbox may hear and say, with one read per pass. */
final class WatchPeers {
    private final MessageWatch.Parts parts;

    WatchPeers(MessageWatch.Parts parts) {
        this.parts = parts;
    }

    /**
     * The projects as the pass or move on this thread read them once, so each of its mailboxes does
     * not read them again: each read asks podman for every image and every task.
     */
    private static final ThreadLocal<List<ProjectSummary>> READ = new ThreadLocal<>();

    /** The runtime's labels as the pass or move on this thread read them once. */
    private static final ThreadLocal<ProjectNames.Read> LABELS = new ThreadLocal<>();

    /** The runtime's Porelo tasks as the pass or move on this thread read them once. */
    private static final ThreadLocal<List<org.fuin.porelo.runtime.ContainerSummary>> TASKS =
            new ThreadLocal<>();

    /**
     * Runs a pass or a move with the projects, the runtime's labels and its task containers read
     * once for all of it. Read again for every mailbox and every mailbox directory, an idle pass
     * over eight mailboxes started about 230 podman calls and took half a core. Within work that
     * read them already, it reads nothing again.
     *
     * @param work The work.
     * @return What it returns.
     */
    <T> T readOnce(final java.util.function.Supplier<T> work) {
        if (READ.get() != null) {
            return work.get();
        }
        // All read before any is kept: one that fails leaves nothing on a thread that lives as
        // long as the daemon, which would take it for a read in progress for good.
        final List<ProjectSummary> projects = parts.projects().get();
        final ProjectNames.Read labels = parts.labels().get();
        final List<org.fuin.porelo.runtime.ContainerSummary> tasks = parts.tasks().get();
        final List<org.fuin.porelo.runtime.ContainerSummary> listed = parts.candidates().get();
        READ.set(projects);
        LABELS.set(labels);
        TASKS.set(tasks);
        try {
            return TaskRecipients.within(listed, work);
        } finally {
            READ.remove();
            LABELS.remove();
            TASKS.remove();
        }
    }

    /**
     * Returns this machine's projects: as the running move read them, else read now. A move asked
     * for them three times a mailbox, each time reading every project's file.
     */
    List<ProjectSummary> projects() {
        final List<ProjectSummary> read = READ.get();
        return read != null ? read : parts.projects().get();
    }

    @Nullable String projectOf(final String container) {
        return ProjectNames.of(
                container, labels(), projects().stream().map(ProjectSummary::name).toList());
    }

    /**
     * How long the runtime's labels are taken as they were: a pass asks for every mailbox, and
     * podman is slow.
     */
    private static final long LABELS_KEPT_MILLIS = 5000;

    private volatile ProjectNames.Read labels =
            new ProjectNames.Read(java.util.Map.of(), java.util.Map.of());

    private volatile long labelsAt;

    private java.util.Map<String, String> labels() {
        return read().projects();
    }

    ProjectNames.Read read() {
        final ProjectNames.Read once = LABELS.get();
        if (once != null) {
            return once;
        }
        final long now = System.currentTimeMillis();
        if (now - labelsAt
                > parts.limits().get().polling(Duration.ofMillis(LABELS_KEPT_MILLIS)).toMillis()) {
            labels = parts.labels().get();
            labelsAt = now;
        }
        return labels;
    }

    /**
     * Returns how a task's messages are watched: by its project's file, and held by a person.
     *
     * @param container The task.
     * @return Its project's moderation; for a mailbox whose project or its file is gone, one where
     *     every peer waits for a person, under the project's name or else the task's own.
     */
    Moderation moderationOf(final String container) {
        final String owner = projectOf(container);
        for (final ProjectSummary summary : projects()) {
            if (summary.file() == null || !summary.name().equals(owner)) {
                continue;
            }
            try {
                return parts.moderation()
                        .apply(
                                GateSupport.project(
                                        parts.projectReader().get(), Path.of(summary.file())),
                                chatOf(summary.name(), container));
            } catch (final RuntimeException ex) {
                break;
            }
        }
        return Moderation.of(parts.paths().get(), owner == null ? container : owner);
    }

    /**
     * Returns a task's own key and whom it believes what arrives from: the task keys its project's
     * certifiers certified.
     *
     * @param container The task.
     * @return Its keys; for a mailbox whose project, or its file, cannot be read, keys that believe
     *     nobody: the certifier of a task without a project is no certifier of a named one.
     */
    public MessageSigners keysOf(final String container) {
        final String owner = projectOf(container);
        if (MessageSigners.NO_PROJECT.equals(owner)) {
            return parts.signers().apply(container, null);
        }
        for (final ProjectSummary summary : projects()) {
            if (summary.file() == null || !summary.name().equals(owner)) {
                continue;
            }
            try {
                return parts.signers()
                        .apply(
                                container,
                                GateSupport.project(
                                        parts.projectReader().get(), Path.of(summary.file())));
            } catch (final RuntimeException ex) {
                break;
            }
        }
        return parts.nobody().apply(container, owner);
    }

    /**
     * Returns the names a task is reached by in a message's {@code metadata.to}, as a message is
     * handed out to it and as it is woken for one.
     *
     * @param container The task.
     * @param project Its project; {@code null} when none is known.
     * @return Its short task name, room display names and container name.
     * @throws IOException The task's reservation cannot be read.
     */
    public MailboxGuide.Self self(final String container, final @Nullable String project)
            throws IOException {
        final TaskIdentity identity = parts.recipients().identity(container, project);
        // At its launch a task is reserved, not yet recorded: its first card names it all the same.
        final @Nullable String task =
                identity != null ? identity.task() : reserved(container, project);
        java.util.List<String> room;
        try {
            room =
                    TransportLifecycle.of(
                                    parts.lifecycle().get(),
                                    TransportDirectory.of(parts.paths().get().messaging()))
                            .displayNames(
                                    project == null ? "" : project,
                                    project == null ? null : chatOf(project, container),
                                    container);
        } catch (IOException | RuntimeException ex) {
            // Read again on the next pass; the card must not keep the task's messages from moving.
            room = java.util.List.of();
        }
        return new MailboxGuide.Self(task, room, container);
    }

    @Nullable String reserved(final String container, final @Nullable String project)
            throws IOException {
        if (project == null
                || !container.matches(org.fuin.porelo.core.project.ContainerName.NAME_PATTERN)) {
            return null;
        }
        final TaskReservations.Owner pending = parts.reservations().get().unmade(container);
        return pending != null && project.equals(pending.project()) ? pending.task() : null;
    }

    /**
     * Returns a task's project with its peers, from the one file of that project both are read
     * from, so what is decided about a peer is never another file's.
     *
     * @param container The task.
     * @return Its project, the file read (null when it cannot be read, as {@link #peersOf} lists
     *     none then) and its peers; null when no project owns the task.
     */
    MessageRelease.@Nullable ProjectPeers projectPeersOf(final String container) {
        final String owner = projectOf(container);
        if (owner == null) {
            return null;
        }
        for (final ProjectSummary summary : projects()) {
            if (summary.file() == null || !summary.name().equals(owner)) {
                continue;
            }
            try {
                final Project project =
                        GateSupport.project(parts.projectReader().get(), Path.of(summary.file()));
                return new MessageRelease.ProjectPeers(
                        owner, project, withSiblings(project, container));
            } catch (final RuntimeException ex) {
                break;
            }
        }
        return new MessageRelease.ProjectPeers(owner, null, Mail.none());
    }

    Mail peersOf(final String container) {
        final String owner = projectOf(container);
        for (final ProjectSummary summary : projects()) {
            if (summary.file() == null || !summary.name().equals(owner)) {
                continue;
            }
            try {
                final Project project =
                        GateSupport.project(parts.projectReader().get(), Path.of(summary.file()));
                return withSiblings(project, container);
            } catch (final RuntimeException ex) {
                return Mail.none();
            }
        }
        // A mailbox whose project file is gone still receives: what a peer already sent is
        // delivered, and only sending needs to know where anything goes.
        return Mail.none();
    }

    /**
     * Returns the project's written peers with the other tasks of the task's conversation added.
     *
     * <p><strong>Nobody writes these down.</strong> A peer list somebody has to maintain for tasks
     * this machine starts and stops by itself would be wrong most of the time. Tasks are peers
     * because their starts named the same conversation of one project; a task whose start named
     * none is standalone and has no task and no person as a peer.
     *
     * <p><strong>A written peer of the same name wins.</strong> That is how an exception stays
     * possible and stays explicit: naming a task in {@code mail.peers} sends to what the file says
     * rather than to the task next door.
     *
     * <p><strong>Vouched, because this machine wrote them.</strong> Both mailboxes belong to this
     * installation and this Unix user; a message between them was checked where it was written.
     *
     * @param project The project both tasks belong to.
     * @param container The task asking, which is never its own peer.
     * @return The peers this task may address.
     */
    public Mail withSiblings(final Project project, final String container) {
        final Chat chat = chatOf(project.name(), container);
        // An offline project's start names a conversation and goes on without it.
        if (chat == null
                || project.securityClass() == org.fuin.porelo.core.project.SecurityClass.OFFLINE) {
            return standalone(project.mail());
        }
        final List<Mail.Peer> peers = new ArrayList<>(project.mail().peers());
        final List<String> schemes = TaskChats.schemes(project, this::installed);
        if (!schemes.isEmpty()) {
            final String scheme = schemes.getFirst();
            people(project, chat, scheme, peers);
            siblings(project, chat, container, scheme, peers);
        }
        return new Mail(
                List.copyOf(peers), project.mail().transports(), project.mail().outgoingReported());
    }

    /**
     * Returns the conversation a task takes part in, or {@code null} for a standalone task and for
     * one that reads another task's work, which takes part in none whatever its start named.
     */
    @Nullable Chat chatOf(final String project, final String container) {
        if (parts.reading().test(container)) {
            return null;
        }
        return parts.lifecycle().get().chats().of(project, container);
    }

    /**
     * What a task without a conversation may address: the peers the file names that no conversation
     * reaches. It has no account to send into one with.
     */
    private static Mail standalone(final Mail mail) {
        return new Mail(
                mail.peers().stream()
                        .filter(peer -> !mail.conversations().contains(peer.transport()))
                        .toList(),
                java.util.Map.of(),
                mail.outgoingReported());
    }

    private List<String> installed() {
        return TaskChats.installed(
                parts.runner(),
                org.fuin.porelo.app.mailbox.TransportDirectory.of(parts.paths().get().messaging()),
                parts.limits().get());
    }

    /** The people in the conversation, together and each by the name they joined with. */
    private void people(
            final Project project,
            final Chat chat,
            final String scheme,
            final List<Mail.Peer> peers) {
        final List<String> written = peers.stream().map(Mail.Peer::name).toList();
        if (!written.contains(Mail.PEOPLE)) {
            peers.add(new Mail.Peer(Mail.PEOPLE, scheme + ":", Mail.Peer.EXTERNAL));
        }
        parts.members()
                .apply(project, chat)
                .forEach(
                        (person, account) -> {
                            if (written.contains(person) || Mail.PEOPLE.equals(person)) {
                                return;
                            }
                            try {
                                peers.add(
                                        new Mail.Peer(
                                                person,
                                                scheme + ":" + account,
                                                Mail.Peer.EXTERNAL));
                            } catch (final org.fuin.porelo.core.project.ProjectException ex) {
                                // A name no peer can carry: that person is reached in the room, as
                                // all of them are.
                            }
                        });
    }

    /** The other tasks of the same conversation, and no other task of the project. */
    private void siblings(
            final Project project,
            final Chat chat,
            final String container,
            final String scheme,
            final List<Mail.Peer> peers) {
        final List<String> written = peers.stream().map(Mail.Peer::name).toList();
        final List<org.fuin.porelo.runtime.ContainerSummary> listed = TASKS.get();
        for (final org.fuin.porelo.runtime.ContainerSummary task :
                listed != null ? listed : parts.tasks().get()) {
            if (task.name().equals(container)
                    || !(parts.identities().apply(task) instanceof TaskIdentities.Found found)
                    || !project.name().equals(found.identity().project())
                    || !chat.equals(chatOf(project.name(), task.name()))
                    || written.contains(found.identity().task())) {
                continue;
            }
            peers.add(new Mail.Peer(found.identity().task(), scheme + ":", Mail.Peer.VOUCHED));
        }
    }

    @Nullable List<org.fuin.porelo.runtime.ContainerSummary> tasks() {
        return TASKS.get();
    }
}
