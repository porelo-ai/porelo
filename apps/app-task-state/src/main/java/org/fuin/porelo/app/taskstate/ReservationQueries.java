package org.fuin.porelo.app.taskstate;

import static org.fuin.porelo.app.taskstate.ClaimFile.taken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.app.taskstate.ClaimFile.Stage;
import org.fuin.porelo.app.taskstate.TaskReservations.ContainerNameTaken;
import org.fuin.porelo.app.taskstate.TaskReservations.Owner;
import org.jspecify.annotations.Nullable;

/**
 * Answers what the claims say: which names are protected, whose they are, which starts are
 * unfinished or gone. It changes nothing, and takes the account name lock only where the answer is
 * one a removal acts on; the others read committed claims without it.
 */
final class ReservationQueries {

    /** Runs work with the account name lock held, as {@link TaskReservations#locked} does. */
    @FunctionalInterface
    interface Locking {

        /**
         * Runs the action with the lock held.
         *
         * @param <T> What it answers.
         * @param action What runs.
         * @return Its answer.
         * @throws IOException When locking or the action fails.
         */
        <T> T locked(TaskReservations.Operation<T> action) throws IOException;
    }

    private final PoreloContext context;
    private final ClaimFile claims;
    private final StateScan scan;
    private final Locking locking;

    /**
     * Constructor with what the answers are read from.
     *
     * @param context Where the containers and the task identities are asked.
     * @param claims The claim files.
     * @param scan What a name has left.
     * @param locking The account name lock.
     */
    ReservationQueries(
            final PoreloContext context,
            final ClaimFile claims,
            final StateScan scan,
            final Locking locking) {
        this.context = context;
        this.claims = claims;
        this.scan = scan;
        this.locking = locking;
    }

    /**
     * Returns the id a name's claim holds for a container that was removed outside Porelo, as
     * {@link TaskReservations#goneId} says. Takes the lock.
     *
     * @param container The task's actual name.
     * @return The id, or {@code null} when the name holds no such task.
     * @throws IOException When the claim or a record cannot be read.
     */
    @Nullable String goneId(String container) throws IOException {
        final String id =
                locking.locked(
                        () -> {
                            final Claim claim = claims.known(container);
                            if (claim == null
                                    || claim.stage() == Stage.RETIRED
                                    || claim.id().isEmpty()
                                    || claim.live()
                                    || recordsOrRefuses(claim)
                                    || context.containers().taskCandidates().stream()
                                            .anyMatch(row -> row.name().equals(container)))
                                return "";
                            return gone(claim.id()) ? claim.id() : "";
                        });
        return id.isEmpty() ? null : id;
    }

    /** One unreadable record keeps its name protected and the others listed. */
    private @Nullable String goneOrProtected(final String container) {
        try {
            return goneId(container);
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** A record that names an id, or one that cannot be trusted, keeps the name protected. */
    private boolean recordsOrRefuses(final Claim claim) throws IOException {
        try {
            return scan.recorded(claim) != null;
        } catch (ContainerNameTaken refused) {
            return true;
        }
    }

    /**
     * Returns the tasks whose container was removed outside Porelo, as {@link #goneId} decides.
     * Takes the lock.
     *
     * @return Each one's actual name with its owner, in the order the claims are read.
     * @throws IOException When a claim cannot be read.
     */
    Map<String, Owner> goneTasks() throws IOException {
        return locking.locked(
                () -> {
                    final Map<String, Owner> found = new LinkedHashMap<>();
                    for (String container : protectedNames()) {
                        final Claim claim = claims.known(container);
                        if (claim != null && goneOrProtected(container) != null)
                            found.put(container, new Owner(claim.project(), claim.task()));
                    }
                    return found;
                });
    }

    /**
     * Returns whether podman knows no container of this id: asked by the id and in its listing, as
     * {@link TaskReservations#forgetGone} asks, so one answer alone frees nothing.
     *
     * @param id The container id.
     * @return Whether both answers say it is gone.
     */
    boolean gone(final String id) {
        return context.containers().stateOf(id)
                        == org.fuin.porelo.runtime.container.ContainerState.ABSENT
                && context.containers().taskCandidates().stream()
                        .noneMatch(row -> id.equals(row.id()));
    }

    /**
     * Reads committed owners without locking; safe inside a vault update. Corruption protects the
     * name.
     *
     * @return The actual names whose claim is not retired, or does not read.
     * @throws IOException When the identity directory cannot be read.
     */
    Set<String> protectedNames() throws IOException {
        return new LinkedHashSet<>(
                claims.claimed(
                        name -> {
                            try {
                                return claims.required(name).stage() != Stage.RETIRED;
                            } catch (IOException | RuntimeException ex) {
                                return true;
                            }
                        }));
    }

    /**
     * Returns the retained logical owner, including retired tasks whose transport accounts still
     * exist. Takes no lock.
     *
     * @param container The actual name.
     * @return The owner, or {@code null} when the claim is absent or does not read.
     */
    @Nullable Owner owner(String container) {
        final Claim claim = claims.known(container);
        return claim == null ? null : new Owner(claim.project(), claim.task());
    }

    /**
     * Returns the logical names claimed by this project, including starts with no container yet.
     * Takes no lock.
     *
     * @param project The project.
     * @return The task names.
     * @throws IOException When the identity directory cannot be read.
     */
    Set<String> tasks(String project) throws IOException {
        final Set<String> tasks = new LinkedHashSet<>();
        for (String container : protectedNames()) {
            final Claim owner = claims.known(container);
            if (owner != null && owner.project().equals(project)) tasks.add(owner.task());
        }
        return tasks;
    }

    /**
     * Returns the tasks that may work on a repository, as {@link TaskReservations#worksOn} says.
     * Called under the name lock.
     *
     * @param project The project.
     * @param repository The repository's name there.
     * @return Their actual names.
     * @throws IOException When a claim cannot be read.
     */
    List<String> worksOn(String project, String repository) throws IOException {
        final Set<String> names = new LinkedHashSet<>();
        for (String container : protectedNames()) {
            final Claim claim = claims.required(container);
            final ClaimFile.Branch branch = claim.branch();
            final boolean named = branch != null && branch.repository().equals(repository);
            if (claim.project().equals(project)
                    && (claim.live()
                            ? branch == null || named
                            : claim.stage() == Stage.CREATED && named)) {
                names.add(container);
            }
        }
        // By its label too: a task on a host and one that only reads claim no branch.
        context.containers().taskCandidates().stream()
                .filter(row -> project.equals(row.project()))
                .filter(row -> repository.equals(row.repository()))
                .forEach(row -> names.add(row.name()));
        return List.copyOf(names);
    }

    /**
     * Returns the actual names whose retired claim names this project, as {@link
     * TaskReservations#retiredNames} says. Takes no lock.
     *
     * @param project The project.
     * @return The names, sorted.
     * @throws IOException When the identity directory cannot be read.
     */
    List<String> retiredNames(String project) throws IOException {
        final List<String> names =
                claims.claimed(
                        name -> {
                            final Claim owner = claims.known(name);
                            return owner != null
                                    && owner.stage() == Stage.RETIRED
                                    && owner.project().equals(project);
                        });
        java.util.Collections.sort(names);
        return List.copyOf(names);
    }

    /**
     * Returns the projects with recoverable attempts, which orphan detection cannot clear. Takes no
     * lock.
     *
     * @return The projects.
     * @throws IOException When a claim cannot be read.
     */
    Set<String> projects() throws IOException {
        final Set<String> projects = new LinkedHashSet<>();
        for (String container : protectedNames()) {
            projects.add(claims.required(container).project());
        }
        return projects;
    }

    /**
     * Says whether an exact actual name in a committed pending claim can be selected for removal
     * without an id. Takes the lock.
     *
     * @param container The actual name.
     * @return Whether it can.
     * @throws IOException When the claim cannot be read.
     */
    boolean pendingRemoval(String container) throws IOException {
        return locking.locked(() -> unmade(container) != null);
    }

    /**
     * Returns the actual names of the starts of a task, by the task's own name, whose container is
     * confirmed absent. Takes the lock.
     *
     * @param task The task's own name, as its start was given it.
     * @return Their actual names, possibly none.
     * @throws IOException When the claims cannot be read.
     */
    List<String> unmadeNamed(String task) throws IOException {
        return locking.locked(
                () -> {
                    final List<String> named = new java.util.ArrayList<>();
                    for (String container : protectedNames()) {
                        final Claim owner = claims.known(container);
                        if (owner == null || !owner.task().equals(task)) continue;
                        try {
                            if (unmade(container) != null) named.add(container);
                        } catch (ContainerNameTaken made) {
                            // Its container exists: a task the lookup by identity finds, not this.
                        }
                    }
                    return List.copyOf(named);
                });
    }

    /**
     * Returns the owner of a start or removal whose container is confirmed absent, which an
     * explicit removal may finish. Takes no lock; its callers hold it.
     *
     * @param container The actual name.
     * @return The owner, or {@code null} when the name holds no such start.
     * @throws ContainerNameTaken When its container exists.
     * @throws IOException When the claim cannot be read.
     */
    @Nullable Owner unmade(String container) throws IOException {
        final Claim owner = claims.read(container, "", "");
        if (owner == null || owner.stage() == Stage.RETIRED) return null;
        scan.rejectLinks(owner);
        if (scan.recorded(owner) != null) return null;
        if (!owner.id().isEmpty()
                && context.containers().stateOf(owner.id())
                        != org.fuin.porelo.runtime.container.ContainerState.ABSENT) {
            throw taken(owner.project(), owner.task(), container, owner);
        }
        if (context.containers().poreloContainers().contains(container)) {
            throw taken(owner.project(), owner.task(), container, owner);
        }
        return new Owner(owner.project(), owner.task());
    }

    /**
     * Returns the starts whose host state or secrets cannot be cleared, even before a container
     * exists. Takes no lock.
     *
     * @return Their actual names.
     * @throws IOException When a claim cannot be read.
     */
    Set<String> unfinishedNames() throws IOException {
        final Set<String> containers = new LinkedHashSet<>(context.containers().poreloContainers());
        final Set<String> unfinished = new LinkedHashSet<>();
        for (String container : protectedNames()) {
            final Claim owner = claims.required(container);
            if (owner.live() || owner.stage() == Stage.RESERVED || !containers.contains(container))
                unfinished.add(container);
        }
        return unfinished;
    }

    /**
     * Returns the claims of a project whose container is gone, as {@link
     * TaskReservations#goneStarts} says. Called under the name lock.
     *
     * @param project The project.
     * @return Container name to the task's own name, in claim order.
     * @throws IOException When the claims cannot be read.
     */
    Map<String, String> goneStarts(String project) throws IOException {
        final Set<String> containers = new LinkedHashSet<>(context.containers().poreloContainers());
        final Map<String, String> gone = new LinkedHashMap<>();
        for (String container : protectedNames()) {
            final Claim owner = claims.known(container);
            if (owner != null && owner.project().equals(project) && goneStart(owner, containers))
                gone.put(container, owner.task());
        }
        return gone;
    }

    /** Whether a claim is a created, not live start whose container {@link #goneId} calls gone. */
    private boolean goneStart(final Claim owner, final Set<String> containers) {
        return owner.stage() == Stage.CREATED
                && !owner.live()
                && !containers.contains(owner.container())
                && goneOrProtected(owner.container()) != null;
    }

    /**
     * Says why a project cannot be cleared, as {@link TaskReservations#projectBusy(String)} says.
     * Called under the name lock.
     *
     * @param project The project.
     * @return The reason, or {@code null} when nothing holds the project.
     * @throws IOException When a claim cannot be read.
     */
    @Nullable String projectBusy(String project) throws IOException {
        return projectBusy(project, Set.of());
    }

    /**
     * Says why a project cannot be cleared, as {@link TaskReservations#projectBusy(String, Set)}
     * says. Called under the name lock.
     *
     * @param project The project.
     * @param except Claims the caller retires.
     * @return The reason, or {@code null} when nothing holds the project.
     * @throws IOException When a claim cannot be read.
     */
    @Nullable String projectBusy(String project, Set<String> except) throws IOException {
        final Set<String> containers = new LinkedHashSet<>(context.containers().poreloContainers());
        for (String container : protectedNames()) {
            if (except.contains(container)) continue;
            final Claim owner = claims.required(container);
            if (owner.project().equals(project)
                    && (owner.live()
                            || owner.stage() == Stage.RESERVED
                            || !containers.contains(container))) {
                return "task "
                        + owner.task()
                        + " has an unfinished start; retry it, or remove it with 'porelo task"
                        + " remove "
                        + container
                        + "'"
                        + (goneStart(owner, containers)
                                ? "; its container is gone, so --force finishes it and retires its"
                                        + " claim"
                                : "");
            }
        }
        return null;
    }

    /**
     * Reads the original owner kept after removal, without taking a lock or adopting a task.
     *
     * @param paths The account's paths.
     * @param container The actual name.
     * @return The owner with the id its start made, or empty when none is kept.
     * @throws IOException When the claim does not read.
     */
    static java.util.Optional<TaskIdentity> historical(PoreloPaths paths, String container)
            throws IOException {
        final Claim owner;
        try {
            owner = new ClaimFile(paths).required(container);
        } catch (NoSuchFileException absent) {
            return java.util.Optional.empty();
        }
        if (owner.project().isEmpty() || owner.id().isEmpty()) return java.util.Optional.empty();
        return java.util.Optional.of(
                new TaskIdentity(
                        container.equals(
                                        org.fuin.porelo.core.project.ContainerName.contract(
                                                owner.project(), owner.task()))
                                ? TaskIdentity.Format.LEGACY
                                : TaskIdentity.Format.ENCODED,
                        owner.project(),
                        owner.task(),
                        container,
                        owner.id()));
    }

    /**
     * Whether the name's task was removed: its claim is retired. Read without the name lock; a
     * missing or unreadable claim is no removal.
     *
     * @param container The actual name.
     * @return Whether it was.
     */
    boolean removed(String container) {
        final Claim owner = claims.known(container);
        return owner != null && owner.stage() == Stage.RETIRED;
    }

    /**
     * Only explicitly retired scopes may be pruned; unidentified vault leftovers keep their name.
     * Read without the name lock.
     *
     * @param container The actual name.
     * @return Whether the name's claim is retired with its owner, and nothing it left says
     *     otherwise.
     */
    boolean retired(String container) {
        final Claim owner = claims.known(container);
        if (owner == null || owner.stage() != Stage.RETIRED || owner.project().isEmpty())
            return false;
        if (Files.notExists(
                        context.paths().tasks().containerState(container),
                        LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(
                        context.paths().tasks().taskRecord(container), LinkOption.NOFOLLOW_LINKS))
            return true;
        return new TaskIdentities(context).retained(container) instanceof TaskIdentities.Found found
                && owner.owner(found.identity().project(), found.identity().task())
                && owner.id().equals(found.identity().recordedId());
    }

    /**
     * Checks committed metadata against the recorded owner; a legacy task may have no claim yet.
     * Read without the name lock.
     *
     * @param paths The account's paths.
     * @param identity The recorded owner.
     * @return Whether the claim agrees, or there is none.
     * @throws IOException When the claim does not read.
     */
    static boolean matches(PoreloPaths paths, TaskIdentity identity) throws IOException {
        final Claim owner;
        try {
            owner = new ClaimFile(paths).required(identity.container());
        } catch (NoSuchFileException absent) {
            return true;
        }
        return owner.stage() != Stage.RETIRED
                && owner.owner(identity.project(), identity.task())
                && (owner.id().isEmpty() || owner.id().equals(identity.recordedId()));
    }
}
