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
                                        parts.projectReader().get(), Path.of(summary.file())));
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
                            .displayNames(project == null ? "" : project, container);
        } catch (IOException | RuntimeException ex) {
            // Read again on the next pass; the card must not keep the task's messages from moving.
            room = java.util.List.of();
        }
        return new MailboxGuide.Self(task, room, container);
    }

    @Nullable String reserved(final String container, final @Nullable String project)
            throws IOException {
        if (project == null
                || !container.matches(org.fuin.porelo.runtime.ContainerName.NAME_PATTERN)) {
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
     * Returns the project's written peers with its own other tasks added.
     *
     * <p><strong>Nobody writes these down.</strong> A project is a unit of work over one or more
     * repositories and a task works on exactly one of them, so coordination between repositories
     * happens between tasks - and a peer list somebody has to maintain for tasks this machine
     * starts and stops by itself would be wrong most of the time. The tasks of one project are
     * peers because they are tasks of one project.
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
        final List<org.fuin.porelo.core.project.Mail.Peer> peers =
                new ArrayList<>(project.mail().peers());
        // The people in the project's conversation, whom nobody has to write down.
        final org.fuin.porelo.core.project.Mail.Peer people = project.mail().people();
        if (people != null) {
            peers.add(people);
        }
        // And each of them by the name they joined with, reached in a direct chat with them
        // (2026-10-04).
        final java.util.Set<String> rooms = project.mail().conversations();
        if (!rooms.isEmpty()) {
            final List<String> named =
                    peers.stream().map(org.fuin.porelo.core.project.Mail.Peer::name).toList();
            parts.members()
                    .apply(project)
                    .forEach(
                            (person, account) -> {
                                if (!named.contains(person)
                                        && !org.fuin.porelo.core.project.Mail.PEOPLE.equals(
                                                person)) {
                                    try {
                                        peers.add(
                                                new org.fuin.porelo.core.project.Mail.Peer(
                                                        person,
                                                        rooms.iterator().next() + ":" + account,
                                                        org.fuin.porelo.core.project.Mail.Peer
                                                                .EXTERNAL));
                                    } catch (
                                            final org.fuin.porelo.core.project.ProjectException
                                                    ex) {
                                        // A name no peer can carry: that person is reached in the
                                        // room, as all of them are.
                                    }
                                }
                            });
        }
        final List<String> written =
                peers.stream().map(org.fuin.porelo.core.project.Mail.Peer::name).toList();
        final List<org.fuin.porelo.runtime.ContainerSummary> listed = TASKS.get();
        for (final org.fuin.porelo.runtime.ContainerSummary task :
                listed != null ? listed : parts.tasks().get()) {
            final String name = task.name();
            final TaskIdentities.Result selected = parts.identities().apply(task);
            if (name.equals(container)
                    || !(selected instanceof TaskIdentities.Found found)
                    || !project.name().equals(found.identity().project())) {
                continue;
            }
            final String sibling = found.identity().task();
            if (written.contains(sibling)) {
                continue;
            }
            // Through the project's conversation, on whichever transport keeps it: a person in it
            // sees what the tasks say to each other. A project without one is standalone - its
            // tasks do not message each other at all (decided on 2026-09-30, when the local
            // transport was retired).
            final java.util.Set<String> conversations = project.mail().conversations();
            if (conversations.isEmpty()) {
                break;
            }
            peers.add(
                    new org.fuin.porelo.core.project.Mail.Peer(
                            sibling,
                            conversations.iterator().next() + ":",
                            org.fuin.porelo.core.project.Mail.Peer.VOUCHED));
        }
        return new Mail(
                List.copyOf(peers), project.mail().transports(), project.mail().outgoingReported());
    }

    @Nullable List<org.fuin.porelo.runtime.ContainerSummary> tasks() {
        return TASKS.get();
    }
}
