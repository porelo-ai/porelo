package org.fuin.porelo.app.taskstate;

import static org.fuin.porelo.app.taskstate.ClaimFile.taken;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.app.taskstate.ClaimFile.Stage;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * Claims actual names before task state is made. The account name lock precedes the vault lock;
 * vault callbacks read committed claims without taking the name lock. A lease belongs to its
 * calling thread and never holds the account lock while an image or helper starts.
 */
public final class TaskReservations {
    private final PoreloContext context;

    enum Publication {
        BEFORE,
        AFTER
    }

    @FunctionalInterface
    interface Fault {
        void at(Publication point) throws IOException;
    }

    private final Fault fault;

    /** The claim files, read and written only under {@link #locked}. */
    private final ClaimFile claims;

    /** What a name has left on this machine. */
    private final StateScan scan;

    /** The answers read from the claims, which take the lock only where they did before. */
    private final ReservationQueries queries;

    private static final ThreadLocal<Map<Path, String>> OWNED =
            ThreadLocal.withInitial(HashMap::new);

    public TaskReservations(PoreloContext context) {
        this(context, point -> {});
    }

    TaskReservations(PoreloContext context, Fault fault) {
        this.context = context;
        this.fault = fault;
        this.claims = new ClaimFile(context.paths());
        this.scan = new StateScan(context.paths());
        this.queries = new ReservationQueries(context, claims, scan, this::locked);
    }

    /** A name already held by a task, or by state whose owner cannot be proved. */
    public static final class ContainerNameTaken extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final String container;
        public final String project;
        public final String task;
        public final @Nullable String ownerProject;
        public final @Nullable String ownerTask;

        /** Whether the owner's container was removed outside Porelo, its record kept. */
        public final boolean gone;

        /**
         * The path in the account's state that holds the name when no owner is proved: a task state
         * path present, or transport state Porelo does not recognize; {@code null} otherwise.
         */
        public final transient @Nullable Path blocking;

        /** Public for {@code app.task}, which uses it from its own package. */
        public ContainerNameTaken(
                String container,
                String project,
                String task,
                @Nullable String ownerProject,
                @Nullable String ownerTask) {
            this(container, project, task, ownerProject, ownerTask, false);
        }

        ContainerNameTaken(
                String container,
                String project,
                String task,
                @Nullable String ownerProject,
                @Nullable String ownerTask,
                boolean gone) {
            this(
                    message(container, ownerProject, ownerTask, gone),
                    container,
                    project,
                    task,
                    ownerProject,
                    ownerTask,
                    gone,
                    null);
        }

        /**
         * A name held by state no owner is proved for, naming the path that holds it.
         *
         * @param container The actual name.
         * @param project The project asking.
         * @param task The task asking.
         * @param retained The path, and what it is.
         */
        ContainerNameTaken(
                String container, String project, String task, StateScan.Retained retained) {
            this(
                    message(container, retained),
                    container,
                    project,
                    task,
                    null,
                    null,
                    false,
                    retained.blocking());
        }

        private ContainerNameTaken(
                String message,
                String container,
                String project,
                String task,
                @Nullable String ownerProject,
                @Nullable String ownerTask,
                boolean gone,
                @Nullable Path blocking) {
            super(message);
            this.gone = gone;
            this.container = container;
            this.project = project;
            this.task = task;
            this.ownerProject = ownerProject;
            this.ownerTask = ownerTask;
            this.blocking = blocking;
        }

        private static String message(
                String container,
                @Nullable String ownerProject,
                @Nullable String ownerTask,
                boolean gone) {
            return gone && ownerProject != null
                    ? "container "
                            + container
                            + " of project "
                            + ownerProject
                            + ", task "
                            + ownerTask
                            + ", was removed outside Porelo, and Porelo still keeps its"
                            + " record; 'porelo task remove "
                            + container
                            + "' clears it, then the name is free"
                    : "container "
                            + container
                            + (ownerProject == null
                                    ? " is occupied or unrecognized"
                                    : " belongs to project " + ownerProject + ", task " + ownerTask)
                            + "; choose another task name";
        }

        private static String message(String container, StateScan.Retained retained) {
            final Path blocking = retained.blocking();
            if (blocking == null) return message(container, null, null, false);
            final String held =
                    "container "
                            + container
                            + " is held by "
                            + StateScan.UnrecognizedState.shown(blocking);
            return switch (retained.hold()) {
                case OWNERLESS ->
                        held
                                + ", which no task of this account owns; remove it or choose another"
                                + " task name";
                case UNRECOGNIZED ->
                        held
                                + ", which Porelo does not recognize; 'porelo doctor' says how to"
                                + " clear it";
                case UNREADABLE ->
                        held + ", which Porelo cannot read; 'porelo doctor' says what to check";
            };
        }
    }

    /**
     * What a retired task left could not be removed before a new reservation; its message is the
     * safe refusal, naming the leftover's kind and how to clear it, never a path.
     */
    public static final class LeftoverNotDeleted extends IOException {
        private static final long serialVersionUID = 1L;

        /** The refusal for a leftover mailbox. */
        public static final String MAILBOX =
                "could not delete the retired task's leftover mailbox; run 'porelo prune' and"
                        + " start again";

        /** The refusal for a reviewer's leftover served repository, which no prune lists. */
        public static final String SERVED_REPOSITORY =
                "could not delete the retired task's leftover served repository under 'pinned' in"
                        + " Porelo's state directory; delete it and start again";

        /** The refusal this one says. */
        private final String detail;

        private LeftoverNotDeleted(final String detail, final IOException cause) {
            super(detail, cause);
            this.detail = detail;
        }

        /**
         * Returns the safe refusal.
         *
         * @return One of {@link #MAILBOX} and {@link #SERVED_REPOSITORY}.
         */
        public String detail() {
            return detail;
        }
    }

    /** Work performed with the account name lock held. */
    @FunctionalInterface
    public interface Operation<T> {
        T run() throws IOException;
    }

    /** The caller owns this attempt until it finishes or fails. */
    public final class Lease implements AutoCloseable {
        private final String container;
        private final String attempt;
        private final boolean made;
        private final boolean ours;
        private boolean closed;

        private Lease(Claim claim, boolean made, boolean ours) {
            container = claim.container();
            attempt = claim.attempt();
            this.made = made;
            this.ours = ours;
            OWNED.get().put(claims.claimKey(container), attempt);
        }

        public String attempt() {
            return attempt;
        }

        /**
         * Says whether the name's container was there, made and recorded, when this lease was
         * taken: a lease a start that brings the task back holds, and one a start that makes the
         * task must not go on with. Such a start lost the name to the start that made it, whose
         * finished attempt it was handed, and everything in the name's state directory is that
         * start's.
         *
         * @return Whether the container exists under its recorded id.
         */
        public boolean made() {
            return made;
        }

        /**
         * Ends this start's own claim when the start was refused before it made anything: no
         * enrolment, state, secret or container is under the name, so nothing is left to protect
         * and the claim would only hold the project against its removal. A start refused for a key
         * in its tree left one, and the project could not be removed until a task that never
         * existed was (2026-11-14).
         *
         * <p>Only a claim this lease made itself, still reserved, with no id and no container: an
         * attempt it took back from an earlier start that died keeps protecting what that start may
         * have made.
         *
         * @return Whether the claim was ended.
         * @throws IOException When the claims cannot be read or written.
         */
        public boolean withdraw() throws IOException {
            if (!ours || closed) return false;
            return locked(
                    () -> {
                        final Claim old = claims.read(container, "", "");
                        if (old == null
                                || !old.attempt().equals(attempt)
                                || old.stage() != Stage.RESERVED
                                || !old.id().isEmpty()
                                || scan.recorded(old) != null
                                || context.containers().poreloContainers().contains(container)) {
                            return Boolean.FALSE;
                        }
                        claims.write(
                                new Claim(
                                        old.project(),
                                        old.task(),
                                        container,
                                        attempt,
                                        Stage.RETIRED,
                                        "",
                                        0,
                                        ""),
                                true);
                        // Let go here, under the same lock: a close of its own afterwards could
                        // meet another start's claim on the freed name.
                        closed = true;
                        OWNED.get().remove(claims.claimKey(container), attempt);
                        return Boolean.TRUE;
                    });
        }

        /**
         * Claims the branch the task's work goes to, beside its name and for as long as it: two
         * starts at once would otherwise both find it free.
         *
         * @param repository The repository's name in the task's project.
         * @param branch The branch, without {@code refs/heads/}.
         * @param address Where it is pushed, or "" when nowhere is known.
         * @return The actual name of another task that has claimed it, there or at that address;
         *     empty once it is claimed.
         * @throws ContainerNameTaken When another task's claim does not read.
         * @throws IOException When the claims cannot be listed or written.
         */
        public java.util.Optional<String> claimBranch(
                String repository, String branch, String address) throws IOException {
            return locked(
                    () -> {
                        final Claim own = claims.required(container);
                        if (!own.attempt().equals(attempt))
                            throw taken(own.project(), own.task(), container, own);
                        final var wanted = new ClaimFile.Branch(repository, branch, address);
                        for (String other : claims.claimed(name -> !name.equals(container))) {
                            // One that does not read may hold the branch, so it refuses the start.
                            final Claim claim = claims.read(other, own.project(), own.task());
                            if (claim == null) continue;
                            final ClaimFile.Branch held = claim.branch();
                            if (held != null
                                    && claim.stage() != Stage.RETIRED
                                    && claim.project().equals(own.project())
                                    && wanted.meets(held)) return java.util.Optional.of(other);
                        }
                        claims.write(own.on(wanted), true);
                        return java.util.Optional.empty();
                    });
        }

        /** Called only after both copies of podman's id have been recorded. */
        public void created(String id) throws IOException {
            locked(
                    () -> {
                        final Claim old = claims.required(container);
                        if (!old.attempt().equals(attempt) || !id.equals(scan.recorded(old))) {
                            throw taken(old.project(), old.task(), container, old);
                        }
                        claims.write(
                                new Claim(
                                        old.project(),
                                        old.task(),
                                        container,
                                        attempt,
                                        Stage.CREATED,
                                        id,
                                        old.pid(),
                                        old.started(),
                                        old.branch()),
                                true);
                        return Boolean.TRUE;
                    });
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            try {
                locked(
                        () -> {
                            final Claim old = claims.required(container);
                            if (!old.attempt().equals(attempt))
                                throw new IOException("Task attempt changed: " + container);
                            claims.write(old.held(0, ""), true);
                            return Boolean.TRUE;
                        });
            } finally {
                closed = true;
                OWNED.get().remove(claims.claimKey(container), attempt);
            }
        }
    }

    /** Claims a fresh name, or continues exactly the supplied attempt. */
    public Lease reserve(String project, String task, String container, String attempt)
            throws IOException {
        return locked(() -> reserveLocked(project, task, container, attempt));
    }

    /** Refuses a held name before credential preflight without claiming a free name. */
    public void checkClaim(String project, String task, String container) throws IOException {
        locked(
                () -> {
                    final Claim claim = claims.read(container, project, task);
                    if (claim != null && (!claim.owner(project, task) || claim.live()))
                        throw taken(project, task, container, claim);
                    return Boolean.TRUE;
                });
    }

    /** Recovers a dead or finished holder's original attempt; a new attempt never replaces it. */
    public Lease start(String project, String task, String container) throws IOException {
        return locked(
                () -> {
                    final Claim previous = claims.read(container, project, task);
                    return reserveLocked(
                            project,
                            task,
                            container,
                            previous != null
                                            && previous.owner(project, task)
                                            && previous.stage() != Stage.RETIRED
                                    ? previous.attempt()
                                    : UUID.randomUUID().toString());
                });
    }

    private Lease reserveLocked(String project, String task, String container, String attempt)
            throws IOException {
        if (!project.matches(org.fuin.porelo.core.project.Project.NAME_PATTERN)
                || !task.matches(org.fuin.porelo.core.project.Project.TASK_NAME_PATTERN)
                || attempt.isBlank())
            throw new IllegalArgumentException("Invalid reservation owner or attempt");
        ClaimFile.validate(container);
        final Claim old = claims.read(container, project, task);
        if (old != null) {
            if (!old.owner(project, task) || old.live()) throw taken(project, task, container, old);
            if (old.stage() == Stage.RETIRED) {
                scan.rejectLinks(old);
                if (context.containers().poreloContainers().contains(container)
                        || context.recordedId(container) != null
                        || Files.exists(
                                context.paths().tasks().containerState(container),
                                LinkOption.NOFOLLOW_LINKS)
                        || Files.exists(
                                context.paths().tasks().taskRecord(container),
                                LinkOption.NOFOLLOW_LINKS)) {
                    throw taken(project, task, container, old);
                }
                // Still under the name lock: no new task may inherit the removed task's mail,
                // and no other start may claim the name between this delete and publication.
                try {
                    new Mailbox(context.paths().messaging().mailbox(container))
                            .delete(context.limits());
                } catch (final IOException ex) {
                    throw new LeftoverNotDeleted(LeftoverNotDeleted.MAILBOX, ex);
                }
                // Nor serve, as a new reviewer, what the removed one was pinned to.
                try {
                    org.fuin.porelo.gate.PinnedRepository.remove(
                            context.paths().tasks().pinnedRepository(container));
                } catch (final IOException ex) {
                    throw new LeftoverNotDeleted(LeftoverNotDeleted.SERVED_REPOSITORY, ex);
                }
                final Claim fresh =
                        new Claim(
                                project,
                                task,
                                container,
                                attempt,
                                Stage.RESERVED,
                                "",
                                ProcessHandle.current().pid(),
                                processStart());
                if (context.vault().exists()) {
                    final var opener = context.opener();
                    if (opener.isEmpty())
                        throw new VaultException(
                                "the vault is locked; run '"
                                        + context.vault().unlockCommand()
                                        + "' and start again");
                    context.vault()
                            .update(
                                    opener.get(),
                                    entries -> {
                                        try {
                                            claims.write(fresh, true);
                                        } catch (IOException ex) {
                                            throw new UncheckedIOException(ex);
                                        }
                                        return entries;
                                    });
                } else claims.write(fresh, true);
                return new Lease(fresh, false, true);
            }
            if (!old.attempt().equals(attempt)) throw taken(project, task, container, old);
            reconcile(old);
            final String recorded = scan.recorded(old);
            final Claim next =
                    new Claim(
                            old.project(),
                            old.task(),
                            container,
                            old.attempt(),
                            recorded == null ? old.stage() : Stage.CREATED,
                            recorded == null ? old.id() : recorded,
                            ProcessHandle.current().pid(),
                            processStart(),
                            old.branch());
            claims.write(next, true);
            // A recorded id survived reconcile only with its container listed under it.
            return new Lease(next, recorded != null, false);
        }
        for (String other : queries.protectedNames()) {
            final Claim owner = claims.known(other);
            if (owner != null && !other.equals(container) && owner.owner(project, task))
                throw taken(project, task, container, owner);
        }
        final List<ContainerSummary> candidates = context.containers().taskCandidates();
        TaskIdentity verified = null;
        boolean listed = false;
        for (ContainerSummary candidate : candidates) {
            final TaskIdentities.Result result = new TaskIdentities(context).read(candidate);
            if (candidate.name().equals(container)) {
                if (!(result instanceof TaskIdentities.Found found))
                    throw taken(project, task, container, null);
                verified = found.identity();
                listed = true;
                if (!verified.project().equals(project) || !verified.task().equals(task)) {
                    throw new ContainerNameTaken(
                            container, project, task, verified.project(), verified.task());
                }
            } else if (result instanceof TaskIdentities.Found found
                    && found.identity().project().equals(project)
                    && found.identity().task().equals(task)) {
                throw new ContainerNameTaken(container, project, task, project, task);
            }
        }
        if (context.containers().poreloContainers().contains(container) && verified == null) {
            throw taken(project, task, container, null);
        }
        final StateScan.@Nullable Retained occupiedState;
        try {
            occupiedState = verified == null ? scan.retainedBy(container) : null;
        } catch (UncheckedIOException | org.fuin.porelo.contracts.base.JsonException ex) {
            // A last resort: the walk names each path it cannot read or parse itself.
            throw taken(project, task, container, null);
        }
        if (occupiedState != null) {
            final TaskIdentities.Result retained = new TaskIdentities(context).retained(container);
            if (retained instanceof TaskIdentities.Found found
                    && found.identity().project().equals(project)
                    && found.identity().task().equals(task)) {
                // The task's own retained state: a stopped or kept task coming back.
                verified = found.identity();
            } else if (retained instanceof TaskIdentities.Found found) {
                throw new ContainerNameTaken(
                        container,
                        project,
                        task,
                        found.identity().project(),
                        found.identity().task());
            } else {
                throw new ContainerNameTaken(container, project, task, occupiedState);
            }
        }
        final Claim fresh =
                new Claim(
                        project,
                        task,
                        container,
                        attempt,
                        verified == null ? Stage.RESERVED : Stage.CREATED,
                        verified == null ? "" : verified.recordedId(),
                        ProcessHandle.current().pid(),
                        processStart());
        // The claim is published under the vault lock too, so its pruning census cannot miss it.
        if (verified == null && context.vault().exists()) {
            final var opener = context.opener();
            if (opener.isEmpty())
                throw new VaultException(
                        "the vault is locked; run '"
                                + context.vault().unlockCommand()
                                + "' and start again");
            final boolean known = verified != null;
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                if (!known
                                        && entries.keySet().stream()
                                                .anyMatch(
                                                        name -> StateScan.scope(name, container))) {
                                    throw taken(project, task, container, null);
                                }
                                try {
                                    publish(fresh);
                                } catch (IOException ex) {
                                    throw new UncheckedIOException(ex);
                                }
                                return entries;
                            });
        } else {
            publish(fresh);
        }
        return new Lease(fresh, listed, fresh.stage() == Stage.RESERVED);
    }

    private void reconcile(Claim claim) throws IOException {
        scan.rejectLinks(claim);
        final String name = claim.container();
        final String recorded = scan.recorded(claim);
        final boolean occupied = context.containers().poreloContainers().contains(name);
        if (occupied || !claim.id().isEmpty() || recorded != null) {
            final var row =
                    context.containers().taskCandidates().stream()
                            .filter(item -> item.name().equals(name))
                            .findFirst();
            if (row.isEmpty()
                    || recorded == null
                    || !recorded.equals(row.get().id())
                    || !(new TaskIdentities(context).read(row.get())
                            instanceof TaskIdentities.Found found)
                    || !found.identity().project().equals(claim.project())
                    || !found.identity().task().equals(claim.task())) {
                // Only where no folder records the id: that is the state removal clears.
                if (row.isEmpty()
                        && !occupied
                        && recorded == null
                        && !claim.id().isEmpty()
                        && queries.gone(claim.id())) {
                    throw new ContainerNameTaken(
                            name,
                            claim.project(),
                            claim.task(),
                            claim.project(),
                            claim.task(),
                            true);
                }
                throw taken(claim.project(), claim.task(), name, claim);
            }
        }
    }

    /**
     * Returns the id a name's claim holds for a container that was removed outside Porelo: no
     * folder records an id any more, and podman knows neither that id nor a container of the name.
     *
     * @param container The task's actual name.
     * @return The id, or {@code null} when the name holds no such task.
     * @throws IOException When the claim or a record cannot be read.
     */
    public @Nullable String goneId(String container) throws IOException {
        return queries.goneId(container);
    }

    /**
     * Returns the tasks whose container was removed outside Porelo, as {@link #goneId} decides.
     *
     * @return Each one's actual name with its owner, in the order the claims are read.
     * @throws IOException When a claim cannot be read.
     */
    public java.util.Map<String, Owner> goneTasks() throws IOException {
        return queries.goneTasks();
    }

    /**
     * Reads committed owners without locking; safe inside a vault update. Corruption protects the
     * name.
     */
    public Set<String> protectedNames() throws IOException {
        return queries.protectedNames();
    }

    /** Retained logical owner, including retired tasks whose transport accounts still exist. */
    public @Nullable Owner owner(String container) {
        return queries.owner(container);
    }

    /** Logical names claimed by this project, including starts with no container yet. */
    public Set<String> tasks(String project) throws IOException {
        return queries.tasks(project);
    }

    /**
     * Returns the tasks that may work on a repository of a project: each whose claim or whose
     * container names it, and each start under way that has not said its repository yet. A start
     * that ended before it made a container is none. Called under the name lock, which every start
     * takes to claim its name.
     *
     * @param project The project.
     * @param repository The repository's name there, never the project's own.
     * @return Their actual names; empty when no task does.
     * @throws IOException When a claim cannot be read.
     */
    public List<String> worksOn(String project, String repository) throws IOException {
        return queries.worksOn(project, repository);
    }

    /**
     * Returns the actual names whose retired claim names this project, the project read from the
     * claim, never from the name. An unreadable claim is no project's. Takes no lock: a caller that
     * acts on the answer holds the name lock while it reads and acts.
     *
     * @param project The project.
     * @return The names, sorted.
     * @throws IOException When the identity directory cannot be read.
     */
    public List<String> retiredNames(String project) throws IOException {
        return queries.retiredNames(project);
    }

    /** Projects with recoverable attempts cannot be cleared by orphan detection. */
    public Set<String> projects() throws IOException {
        return queries.projects();
    }

    /** The committed logical owner of an attempt that has not made a container. */
    public record Owner(String project, String task) {}

    /** Exact actual names in committed pending claims can be selected for removal without an id. */
    public boolean pendingRemoval(String container) throws IOException {
        return queries.pendingRemoval(container);
    }

    /**
     * Returns the actual names of the starts of a task, by the task's own name, whose container is
     * confirmed absent: what an explicit removal named by that name may finish.
     *
     * @param task The task's own name, as its start was given it.
     * @return Their actual names, possibly none, several where projects share the task's name.
     * @throws IOException When the claims cannot be read.
     */
    public List<String> unmadeNamed(String task) throws IOException {
        return queries.unmadeNamed(task);
    }

    /** An explicit removal may finish a start or removal whose container is confirmed absent. */
    public @Nullable Owner unmade(String container) throws IOException {
        return queries.unmade(container);
    }

    /** Unknown historical ownership is retained before any of its last files are removed. */
    public void retainBeforeRemoval(String container) throws IOException {
        locked(
                () -> {
                    if (claims.read(container, "", "") == null) retire(container);
                    return Boolean.TRUE;
                });
    }

    /** Starts whose host state or secrets cannot be cleared, even before a container exists. */
    public Set<String> unfinishedNames() throws IOException {
        return queries.unfinishedNames();
    }

    /** Clearing a project cannot cancel a live or recoverable start. Called under the name lock. */
    public @Nullable String projectBusy(String project) throws IOException {
        return queries.projectBusy(project);
    }

    /**
     * Returns the claims of a project that are created, not live and whose container is gone, as
     * container name to the task's own name. Gone is what {@link #goneId} decides, as the task list
     * and {@code task remove} decide it: no folder records an id, podman lists no container of the
     * name and knows the claim's id neither by itself nor in its listing. A reserved start, a live
     * claim and a claim whose id still names a container are never among them. Called under the
     * name lock.
     *
     * @param project The project.
     * @return The claims a forced clearing may finish, in claim order.
     * @throws IOException When the claims cannot be read.
     */
    public Map<String, String> goneStarts(String project) throws IOException {
        return queries.goneStarts(project);
    }

    /** As {@link #projectBusy(String)}, leaving out the named claims, which the caller retires. */
    public @Nullable String projectBusy(String project, Set<String> except) throws IOException {
        return queries.projectBusy(project, except);
    }

    /**
     * Mutations recheck ownership before deletion, taking the name lock before any vault update.
     */
    public <T> T mutate(String container, Operation<T> action) throws IOException {
        return mutate(container, action, false);
    }

    /**
     * Whether a record an older Porelo wrote is what cannot be read, where the id Porelo recorded
     * beside it still names the container its start made, so a stop reaches it by that id.
     */
    private boolean olderRecord(TaskIdentities.Refused refused, String container) {
        return refused.reason() == TaskIdentities.Reason.INVALID_RECORD
                && container.matches(org.fuin.porelo.core.project.ContainerName.NAME_PATTERN)
                && context.recordedId(container) != null;
    }

    /** A bulk operation already matched the recorded id against its one runtime snapshot. */
    public <T> T mutateRecorded(String container, Operation<T> action) throws IOException {
        return mutate(container, action, true);
    }

    private <T> T mutate(String container, Operation<T> action, boolean recordedOnly)
            throws IOException {
        return locked(
                () -> {
                    Claim old = claims.read(container, "", "");
                    if (old != null
                            && old.live()
                            && !old.attempt().equals(OWNED.get().get(claims.claimKey(container)))) {
                        throw taken(old.project(), old.task(), container, old);
                    }
                    if (old != null) {
                        final String id = scan.recorded(old);
                        if (old.stage() == Stage.RESERVED && id != null) {
                            reconcile(old);
                            old =
                                    new Claim(
                                            old.project(),
                                            old.task(),
                                            container,
                                            old.attempt(),
                                            Stage.CREATED,
                                            id,
                                            old.pid(),
                                            old.started(),
                                            old.branch());
                            claims.write(old, true);
                        }
                    }
                    if (old == null) {
                        final var identities = new TaskIdentities(context);
                        final var identity =
                                recordedOnly
                                        ? identities.retained(container)
                                        : identities.lookup(container, null);
                        if (identity instanceof TaskIdentities.Refused refused
                                && refused.reason() != TaskIdentities.Reason.MISSING
                                && refused.reason() != TaskIdentities.Reason.MISSING_RECORD
                                && !olderRecord(refused, container)) {
                            throw taken("", "", container, null);
                        }
                        if (identity instanceof TaskIdentities.Found found) {
                            final TaskIdentity owner = found.identity();
                            old =
                                    new Claim(
                                            owner.project(),
                                            owner.task(),
                                            container,
                                            UUID.randomUUID().toString(),
                                            Stage.CREATED,
                                            owner.recordedId(),
                                            0,
                                            "");
                            claims.write(old, false);
                        }
                    }
                    return action.run();
                });
    }

    /**
     * Forgets the name's record of a container podman no longer knows: both copies of the recorded
     * id, each only while it still names {@code id}. Podman is asked twice, by the id and in its
     * listing, and a record is kept unless both say the container is gone, as it is when a claim
     * holds that id as the container its start made.
     *
     * @param container The task's actual name.
     * @param id The id the record names.
     * @return Whether a record was forgotten.
     * @throws IOException When a record cannot be read or removed.
     */
    public boolean forgetGone(String container, String id) throws IOException {
        return locked(
                () -> {
                    final Claim claim = claims.known(container);
                    if (claim != null && claim.id().equals(id)) return false;
                    if (context.containers().stateOf(id)
                                    != org.fuin.porelo.runtime.container.ContainerState.ABSENT
                            || context.containers().taskCandidates().stream()
                                    .anyMatch(row -> id.equals(row.id()))) return false;
                    boolean forgotten = false;
                    for (Path directory :
                            List.of(
                                    context.paths().tasks().containerState(container),
                                    context.paths().tasks().taskRecord(container))) {
                        final Path file = directory.resolve(Sidecar.RECORDED_ID);
                        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                                && id.equals(Sidecar.recordedId(directory))) {
                            Files.delete(file);
                            forgotten = true;
                        }
                    }
                    return forgotten;
                });
    }

    /** Retains historical ownership after all task state and secrets have been removed. */
    public void retire(String container) throws IOException {
        locked(
                () -> {
                    final Claim old = claims.read(container, "", "");
                    if (old != null) {
                        if (old.live()
                                && !old.attempt()
                                        .equals(OWNED.get().get(claims.claimKey(container))))
                            throw taken(old.project(), old.task(), container, old);
                        claims.write(
                                new Claim(
                                        old.project(),
                                        old.task(),
                                        container,
                                        old.attempt(),
                                        Stage.RETIRED,
                                        old.id(),
                                        0,
                                        ""),
                                true);
                    } else {
                        claims.write(
                                new Claim(
                                        "",
                                        "",
                                        container,
                                        UUID.randomUUID().toString(),
                                        Stage.RETIRED,
                                        "",
                                        0,
                                        ""),
                                false);
                    }
                    return Boolean.TRUE;
                });
    }

    public <T> T locked(Operation<T> action) throws IOException {
        return FileLocks.holding(lockPath(), action::run);
    }

    /**
     * Says whether the calling thread holds the account's task lock, so nothing it does next may
     * wait on another's program.
     *
     * @return Whether it does.
     */
    public boolean holdsLock() {
        return FileLocks.heldHere(lockPath());
    }

    private Path lockPath() {
        return context.paths().tasks().reservationsLock().toAbsolutePath().normalize();
    }

    Path claim(String container) {
        return claims.claim(container);
    }

    /** Reads the original owner kept after removal, without taking a lock or adopting a task. */
    public static java.util.Optional<TaskIdentity> historical(PoreloPaths paths, String container)
            throws IOException {
        return ReservationQueries.historical(paths, container);
    }

    /**
     * Whether the name's task was removed: its claim is retired. Read without the name lock, so a
     * pass over every mailbox never waits for a removal holding it; a missing or unreadable claim
     * is no removal.
     */
    public boolean removed(String container) {
        return queries.removed(container);
    }

    /**
     * Only explicitly retired scopes may be pruned; unidentified vault leftovers keep their name.
     */
    public boolean retired(String container) {
        return queries.retired(container);
    }

    /**
     * Checks committed metadata against the recorded owner; a legacy task may have no claim yet.
     */
    public static boolean matches(PoreloPaths paths, TaskIdentity identity) throws IOException {
        return ReservationQueries.matches(paths, identity);
    }

    private void publish(Claim fresh) throws IOException {
        fault.at(Publication.BEFORE);
        try {
            claims.write(fresh, false);
            fault.at(Publication.AFTER);
        } catch (IOException ex) {
            try {
                final Claim published = claims.required(fresh.container());
                if (published.attempt().equals(fresh.attempt()))
                    claims.write(published.held(0, ""), true);
            } catch (NoSuchFileException absent) {
                // An interrupted temporary write has not claimed the name.
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    /** Resumes reuse their original attempt, including from task attach and machine restart. */
    public java.util.Optional<Lease> resume(String container) throws IOException {
        return locked(
                () -> {
                    final Claim old = claims.read(container, "", "");
                    if (old != null
                            && old.attempt().equals(OWNED.get().get(claims.claimKey(container))))
                        return java.util.Optional.empty();
                    final TaskIdentities.Result result =
                            new TaskIdentities(context).lookup(container, null);
                    if (!(result instanceof TaskIdentities.Found found)) {
                        if (old != null) {
                            // A start that failed and kept its task left the claim; resuming
                            // that task takes over its original attempt once its holder is gone.
                            if (old.live() || old.project().isEmpty() || old.task().isEmpty())
                                throw taken(old.project(), old.task(), container, old);
                            return java.util.Optional.of(
                                    start(old.project(), old.task(), container));
                        }
                        if (result instanceof TaskIdentities.Refused refused
                                && refused.reason() != TaskIdentities.Reason.MISSING) {
                            throw taken("", "", container, null);
                        }
                        return java.util.Optional.empty();
                    }
                    final TaskIdentity identity = found.identity();
                    return java.util.Optional.of(
                            start(identity.project(), identity.task(), container));
                });
    }

    private static String processStart() throws IOException {
        return new org.fuin.porelo.core.process.ProcessStarts().own();
    }
}
