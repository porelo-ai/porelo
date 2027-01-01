package org.fuin.porelo.app.project;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.TakeOuts;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.UpstreamRecords;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * Removes what Porelo built for a project.
 *
 * <p><strong>Not "deleting the project".</strong> The project file is the operator's, in their own
 * directory, usually beside their own repository, and so is the checkout and the real upstream.
 * None of them is touched. What goes is the gate mirror, the task image, the build directory, the
 * registry entry, the recorded upstream distance, and every task with its container, state and
 * logs. Afterwards the project file is still there and running a task in that directory builds all
 * of it again - which is the property that makes this safe to offer at all.
 *
 * <p><strong>It refuses rather than decides.</strong> Unreviewed pushes exist only in the mirror -
 * nothing else has them, anywhere - and a running task is work being cut off mid-flight. Both stop
 * it, both are named, and {@code force} is how somebody says they meant it. That is the shape
 * {@link TaskControl#stop} already has, so saying it twice means the same thing here as there.
 *
 * <p><strong>The records of a task name go under the name lock, their writers do not.</strong> A
 * hand-in record and a build record are appended without the reservations lock, so a build watch
 * ({@code task watch-builds}) still running for a removed task may append to its build record after
 * the clear has taken it. Such a line names the removed task's commit and is taken by the next
 * clear.
 */
public final class ProjectDeletion {

    /** What became of a deletion. */
    public enum Outcome {

        /** Everything Porelo built for it is gone. */
        DELETED,

        /** What would go, having removed nothing. */
        PREVIEWED,

        /** Refused: work reached the gate and nobody reviewed it. {@code unreviewed} names it. */
        HOLDS_WORK,

        /** Refused: tasks are up. {@code running} names them. */
        TASKS_RUNNING,

        /** Nothing here knows that project. */
        NO_SUCH_PROJECT,

        /** It is {@code default}, which every machine has and which is never removed. */
        BUILT_IN,

        /** Something could not be removed. {@code detail} says what. */
        FAILED
    }

    /**
     * One thing a deletion removes.
     *
     * @param kind MIRROR, IMAGE, BUILD, REGISTRY, UPSTREAM_RECORD, FOLLOWED_CLONE (the clone or its
     *     adjacent lock), TASK, TASK_RECORDS (a task name's hand-in record, record of files taken
     *     out, build record and handed-back file), or CLAIM (a task's claim retired because its
     *     container is gone).
     * @param what The thing itself, as a person would recognise it.
     */
    public record Removal(String kind, String what) {

        /**
         * Returns this as plain values, for a caller that has to put it on a wire.
         *
         * @return The removal.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("kind", kind);
            map.put("what", what);
            return map;
        }
    }

    /**
     * What a deletion did, or would do.
     *
     * @param outcome What became of it.
     * @param removes What goes, or went.
     * @param keeps What is deliberately not touched, named so a confirmation can say it.
     * @param unreviewed Refs nobody reviewed.
     * @param running Tasks that are up.
     * @param detail Why it was refused or what went wrong, or {@code null}.
     */
    public record Result(
            Outcome outcome,
            List<Removal> removes,
            List<String> keeps,
            List<String> unreviewed,
            List<String> running,
            @Nullable String detail) {

        /**
         * Constructor with defensive copies.
         *
         * @param outcome What became of it.
         * @param removes What goes.
         * @param keeps What stays.
         * @param unreviewed Refs nobody reviewed.
         * @param running Tasks that are up.
         * @param detail Why, or {@code null}.
         */
        public Result {
            removes = List.copyOf(removes);
            keeps = List.copyOf(keeps);
            unreviewed = List.copyOf(unreviewed);
            running = List.copyOf(running);
        }

        /**
         * Returns this as plain values.
         *
         * @return The result.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("outcome", outcome.name());
            map.put("removes", removes.stream().map(Removal::asMap).toList());
            map.put("keeps", keeps);
            map.put("unreviewed", unreviewed);
            map.put("running", running);
            map.put("detail", detail == null ? "" : detail);
            return map;
        }
    }

    private final PoreloContext context;

    private final BiConsumer<String, Exception> failures;

    /**
     * Constructor with the context to act through.
     *
     * @param context Where the paths, the runtime and the registry come from.
     */
    public ProjectDeletion(PoreloContext context) {
        this(context, (what, ex) -> {});
    }

    /**
     * Constructor for a caller that logs what fails.
     *
     * @param context Where the paths, the runtime and the registry come from.
     * @param failures Takes what could not be removed and the exception behind it.
     */
    public ProjectDeletion(PoreloContext context, BiConsumer<String, Exception> failures) {
        this.context = context;
        this.failures = failures;
    }

    /**
     * Removes what Porelo built for a project, or reports what that would be.
     *
     * @param project Project name, as {@code Projects} reports it.
     * @param dryRun Whether to report rather than remove.
     * @param force Whether to proceed despite unreviewed work or running tasks.
     * @return What happened, or would have.
     */
    public Result delete(String project, boolean dryRun, boolean force) {
        final TaskReservations reservations = new TaskReservations(context);
        try {
            return reservations.locked(
                    () -> {
                        // With force, a created claim that nothing holds and whose container is
                        // gone is no start to retry: the removal retires it once nothing else
                        // refuses, and the plan names it.
                        final Map<String, String> gone =
                                force ? reservations.goneStarts(project) : Map.of();
                        final String pending = reservations.projectBusy(project, gone.keySet());
                        if (pending != null)
                            return new Result(
                                    Outcome.FAILED,
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    pending);
                        return deleteHeld(project, dryRun, force, gone);
                    });
        } catch (IOException ex) {
            failures.accept("project " + project, ex);
            return new Result(
                    Outcome.FAILED,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    "cannot check task reservations: " + Clearing.reason(ex));
        }
    }

    private Result deleteHeld(
            String project, boolean dryRun, boolean force, Map<String, String> gone) {
        final Prepared prepared = prepare(project, force, gone);
        final Result checked = prepared.result();
        if (dryRun || checked.outcome() != Outcome.PREVIEWED) {
            return checked;
        }
        final Path lock = context.paths().projects().organizationCloneLock(project);
        if (!Files.exists(context.paths().projects().organizationClone(project))
                && !Files.exists(lock)) {
            return remove(project, prepared, force);
        }
        try {
            return FileLocks.holding(
                    lock, () -> finishRemoval(project, remove(project, prepared, force)));
        } catch (IOException ex) {
            failures.accept("project " + project, ex);
            return failed(checked, "could not lock the placed clone: " + Clearing.reason(ex));
        }
    }

    /**
     * What a deletion prepared.
     *
     * @param result The answer so far.
     * @param tasks The project's tasks the inventory lists.
     * @param unlisted Containers of the project's label the inventory does not list, whose
     *     ownership cannot be verified.
     * @param gone The claims a forced clear retires, container name to task: their containers are
     *     gone.
     */
    private record Prepared(
            Result result,
            List<TaskInventory.Task> tasks,
            List<ContainerSummary> unlisted,
            Map<String, String> gone) {}

    private Prepared prepare(String project, boolean force, Map<String, String> gone) {
        if (DefaultProject.is(project)) {
            return new Prepared(
                    new Result(
                            Outcome.BUILT_IN,
                            List.of(),
                            List.of(),
                            List.of(),
                            List.of(),
                            "'"
                                    + project
                                    + "' is always there and is never removed; take a repository out of it with"
                                    + " 'porelo project default remove <repository>'"),
                    List.of(),
                    List.of(),
                    Map.of());
        }

        final ProjectSummary summary =
                new ProjectInventory(context)
                        .projects().stream()
                                .filter(candidate -> candidate.name().equals(project))
                                .findFirst()
                                .orElse(null);
        if (summary == null) {
            return new Prepared(
                    new Result(
                            Outcome.NO_SUCH_PROJECT,
                            List.of(),
                            List.of(),
                            List.of(),
                            List.of(),
                            "nothing here knows a project called " + project),
                    List.of(),
                    List.of(),
                    Map.of());
        }

        final List<TaskInventory.Task> inventory = new TaskInventory(context).tasks();
        final List<TaskInventory.Task> tasks =
                inventory.stream().filter(task -> project.equals(task.project())).toList();
        final List<ContainerSummary> unlisted = unlisted(project, inventory);
        // Asked here, where the plan is made: a container this clear can never take is a refusal,
        // never a removal a preview promises.
        final String untakable = untakable(project, unlisted);
        if (untakable != null) {
            return new Prepared(
                    new Result(
                            Outcome.FAILED, List.of(), List.of(), List.of(), List.of(), untakable),
                    List.of(),
                    List.of(),
                    Map.of());
        }
        // An unlisted container counts as running, whatever its state: nothing verifies whose it
        // is, so only force takes it.
        final List<String> running = new ArrayList<>();
        tasks.stream()
                .filter(TaskInventory.Task::running)
                .map(TaskInventory.Task::name)
                .forEach(running::add);
        unlisted.stream().map(ContainerSummary::name).forEach(running::add);
        final List<String> unreviewed = unreviewedIn(project);

        // Named so a confirmation can say what survives. The interface would otherwise have to know
        // which of a project's things are Porelo's, and being wrong about ownership in a dialog
        // whose job is to say truthfully what is destroyed is the worst place for it.
        final List<String> keeps = new ArrayList<>();
        // NOT a file that sits inside something being removed: naming it here said "kept" and
        // "removed" about the same path, in the same preview. Found by running the published
        // package.
        if (summary.file() != null
                && !Path.of(summary.file())
                        .startsWith(context.paths().projects().organizationClone(project))
                && !Path.of(summary.file()).equals(writtenFile(project))) {
            keeps.add(summary.file());
        }
        keeps.add("the checkout and the real upstream, wherever they are");
        if (context.images().isEmpty()) {
            // Nothing of it is looked at or removed: said, so the preview does not pass over it.
            keeps.add(NO_IMAGES);
        }

        final List<Removal> removes = plan(project, summary, tasks, unlisted, gone);

        if (!force && !unreviewed.isEmpty()) {
            return new Prepared(
                    new Result(
                            Outcome.HOLDS_WORK,
                            removes,
                            keeps,
                            unreviewed,
                            running,
                            unreviewed.size()
                                    + " push(es) reached the gate and nobody reviewed them."
                                    + " Nothing else has them: review or reject them, or say force."),
                    tasks,
                    unlisted,
                    gone);
        }
        if (!force && !running.isEmpty()) {
            return new Prepared(
                    new Result(
                            Outcome.TASKS_RUNNING,
                            removes,
                            keeps,
                            unreviewed,
                            running,
                            running.size()
                                    + " task(s) are still up. Stop them, or say force."
                                    + unverified(unlisted)),
                    tasks,
                    unlisted,
                    gone);
        }
        return new Prepared(
                new Result(Outcome.PREVIEWED, removes, keeps, unreviewed, running, null),
                tasks,
                unlisted,
                gone);
    }

    /** What a deletion names as left alone on a runtime that holds no images of its own. */
    static final String NO_IMAGES =
            "its images: this machine's container runtime holds no images of its own, so none was"
                    + " looked at";

    /** Removes a project's image and its repositories' own images, which are named after it. */
    private static void removeImages(
            final org.fuin.porelo.runtime.container.TaskImages images, final String project) {
        images.remove("porelo/" + project);
        for (final String image : images.list()) {
            if (image.startsWith(
                    "porelo/" + project + org.fuin.porelo.core.project.Project.IMAGE_VARIANT)) {
                images.remove(image);
            }
        }
    }

    /** Names the containers no task record verifies, which only force removes; "" when none. */
    private static String unverified(List<ContainerSummary> unlisted) {
        if (unlisted.isEmpty()) {
            return "";
        }
        return " Of them, "
                + String.join(", ", unlisted.stream().map(ContainerSummary::name).toList())
                + " carry this project's label with no task record that verifies them; only force"
                + " removes them.";
    }

    /**
     * Returns the containers of the project's label that the task inventory does not list: a task
     * whose identity record is missing, or whose recorded id no longer names its container.
     * Selected by the label alone, so a container of another project's label is never among them.
     */
    private List<ContainerSummary> unlisted(String project, List<TaskInventory.Task> inventory) {
        final Set<String> listed =
                inventory.stream().map(TaskInventory.Task::name).collect(Collectors.toSet());
        return context.containers().taskCandidates().stream()
                .filter(row -> project.equals(row.project()))
                .filter(row -> !listed.contains(row.name()))
                .toList();
    }

    /**
     * Says why an unlisted container can never be taken by this clear: its claim names another
     * project, or the runtime reports no id to remove it by.
     *
     * @return Why, or {@code null} when each one can be taken.
     */
    private @Nullable String untakable(String project, List<ContainerSummary> unlisted) {
        final TaskReservations reservations = new TaskReservations(context);
        for (final ContainerSummary row : unlisted) {
            final TaskReservations.Owner owner = reservations.owner(row.name());
            if (owner != null && !owner.project().isEmpty() && !owner.project().equals(project)) {
                return "container "
                        + row.name()
                        + " carries this project's label but its claim names project "
                        + owner.project()
                        + "; nothing was removed";
            }
            final String id = row.id();
            if (id == null || id.isBlank()) {
                return "container "
                        + row.name()
                        + " carries this project's label and the runtime reports no id for it;"
                        + " nothing was removed";
            }
        }
        return null;
    }

    /**
     * Whether an unlisted container's name is the project's, so the records kept under it are the
     * project's to take: its claim names the project, or its name is the one the project and its
     * task label make. A container that only carries the label is removed, and the records under
     * its name, which may be another project's task's, stay.
     */
    private boolean ownName(String project, ContainerSummary row) {
        final TaskReservations.Owner owner = new TaskReservations(context).owner(row.name());
        if (owner != null && owner.project().equals(project)) {
            return true;
        }
        final String task = row.task();
        return task != null
                && !task.isBlank()
                && (ContainerName.isEncoded(project, task, row.name())
                        || ContainerName.contract(project, task).equals(row.name()));
    }

    private Result remove(String project, Prepared prepared, boolean force) {
        final Result checked = prepared.result();
        final List<Removal> removes = checked.removes();
        final List<String> keeps = new ArrayList<>(checked.keeps());
        final List<String> unreviewed = checked.unreviewed();
        final List<String> running = checked.running();
        final String unlistedLeft = removeUnlisted(prepared.unlisted());
        if (unlistedLeft != null) {
            return new Result(Outcome.FAILED, removes, keeps, unreviewed, running, unlistedLeft);
        }
        try {
            for (final TaskInventory.Task task : prepared.tasks()) {
                // Through the same removal 'task remove' uses, so a deletion writes down what a
                // task held exactly as a deliberate removal does. force carries through: a deletion
                // the operator confirmed is not asked again per task.
                //
                // And the answer is READ. It was discarded, and that quietly broke the promise at
                // the top of this class: a task refusing because it holds work the gate never saw
                // was ignored, and the mirror was deleted a moment later - the one place those
                // pushes exist. Nothing reported it, because nothing looked.
                final TaskControl.Stopped removal =
                        new TaskControl(context).remove(task.name(), false, force);
                if (!removal.clean()) {
                    return new Result(
                            Outcome.FAILED,
                            removes,
                            keeps,
                            unreviewed,
                            running,
                            "task " + task.name() + " was not removed: " + removal.why());
                }
                if (!removal.removed()) {
                    return new Result(
                            Outcome.HOLDS_WORK,
                            removes,
                            keeps,
                            List.of(task.name()),
                            running,
                            "task "
                                    + task.name()
                                    + " was not removed: "
                                    + (removal.resultNotKept()
                                            ? removal.why()
                                            : removal.outcome()
                                                    .name()
                                                    .toLowerCase(Locale.ROOT)
                                                    .replace('_', ' '))
                                    + (removal.work() == null ? "" : " - " + removal.work())
                                    + ". Nothing else has been removed. Deal with it, or say"
                                    + " force.");
                }
            }
            // Only for a project that is known and not built in, once its containers are gone:
            // a clearing refused or failed before here retires nothing. Each goes through the
            // removal 'task remove' uses for a start whose container is gone, so its runtime
            // folder, task record, session, secrets and conversations go with its claim.
            final String goneLeft = takeRecords(List.copyOf(prepared.gone().keySet()));
            if (goneLeft != null) {
                return new Result(Outcome.FAILED, removes, keeps, unreviewed, running, goneLeft);
            }
            for (final String name :
                    taskNames(
                            project,
                            prepared.tasks(),
                            prepared.unlisted(),
                            prepared.gone().keySet())) {
                forgetRecords(name);
            }
            context.images().ifPresent(images -> removeImages(images, project));
            final SubtreeSources sources = new SubtreeSources(context);
            for (final Path mirror : mirrorsOf(project)) {
                deleteTree(mirror);
                sources.forgetAll(mirror);
            }
            // The directory the named repositories' mirrors sat in, now that they are gone. It is
            // removed last and only when empty, so a mirror this run could not delete keeps its
            // parent and stays findable rather than being orphaned under a deleted path. What else
            // is in it - a half-made mirror's sibling, a file that is no mirror - is not known to
            // be this project's, so it is kept with its directory and the deletion goes on.
            final Path mirrors = context.paths().xdg().data().resolve("mirrors").resolve(project);
            if (!deleteIfEmpty(mirrors)) {
                keeps.add(mirrors + ", with what it holds that is not known to be this project's");
            }
            deleteTree(context.paths().tasks().buildContext(project));
            final Path buildLock = context.paths().tasks().buildContext(project + ".build.lock");
            if (Files.isRegularFile(buildLock) && FileLocks.free(buildLock)) {
                Files.deleteIfExists(buildLock);
            }
            // And its repositories' own build directories and locks, named after it.
            final Path builds = context.paths().tasks().buildContext(project).getParent();
            if (builds != null && Files.isDirectory(builds)) {
                try (var entries = Files.list(builds)) {
                    for (final Path entry : entries.toList()) {
                        if (entry.getFileName()
                                        .toString()
                                        .startsWith(
                                                project
                                                        + org.fuin.porelo.core.project.Project
                                                                .IMAGE_VARIANT)
                                && (!entry.getFileName().toString().endsWith(".build.lock")
                                        || FileLocks.free(entry))) {
                            deleteTree(entry);
                        }
                    }
                }
            }
            deleteTree(context.paths().projects().organizationClone(project));
            OrganizationProjects.of(context).forget(project);
            // The folders Porelo made are the person's and stay; only their place in it goes.
            final MadeCheckouts made = new MadeCheckouts(context);
            for (final MadeCheckouts.Made each : made.all()) {
                if (each.project().equals(project)) {
                    made.forget(each.path());
                    sources.forgetAll(Path.of(each.path()));
                }
            }
            removeWritten(project);
            // What this machine allowed its repositories' own files to add is the project's too.
            new RepositoryAllowance(context, project).forgetAll();
            Files.deleteIfExists(context.paths().projects().projectRegistry().resolve(project));
            // Each under its lock and after the mirror and file it was measured from, so a measure
            // still running writes nothing back.
            final UpstreamRecords records =
                    new UpstreamRecords(context.paths().projects().upstreamRecords());
            for (final Path record : upstreamRecordsOf(project)) {
                records.remove(record.getFileName().toString());
            }
        } catch (IOException | RuntimeException ex) {
            failures.accept("project " + project, ex);
            return new Result(
                    Outcome.FAILED,
                    removes,
                    keeps,
                    unreviewed,
                    running,
                    "could not finish removing " + project + ": " + Clearing.reason(ex));
        }
        return new Result(Outcome.DELETED, removes, keeps, unreviewed, running, null);
    }

    private Result finishRemoval(String project, Result result) {
        try {
            return FileLocks.holdingThenRemoving(
                    context.paths().projects().organizationCloneLock(project), () -> result);
        } catch (IOException ex) {
            failures.accept("project " + project, ex);
            return failedAfter(result, "could not remove the clone lock: " + Clearing.reason(ex));
        }
    }

    private static Result failedAfter(Result result, String detail) {
        return failed(result, result.detail() == null ? detail : result.detail() + "; " + detail);
    }

    private static Result failed(Result result, String detail) {
        return new Result(
                Outcome.FAILED,
                result.removes(),
                result.keeps(),
                result.unreviewed(),
                result.running(),
                detail);
    }

    /**
     * Stops and removes each unlisted container by its id, then takes its runtime folder, task
     * record and reservation together through the removal 'task remove' uses. When the runtime
     * keeps one, the records of those already removed are taken before the clear fails, and nothing
     * else is touched.
     *
     * @return Why one was left, or {@code null} when none was.
     */
    private @Nullable String removeUnlisted(List<ContainerSummary> unlisted) {
        final List<String> removed = new ArrayList<>();
        for (final ContainerSummary row : unlisted) {
            final String id = Objects.requireNonNull(row.id());
            final String refused = context.containers().remove(id);
            if (refused != null
                    || context.containers().stateOf(id)
                            != org.fuin.porelo.runtime.container.ContainerState.ABSENT) {
                final String left = takeRecords(removed);
                final String before;
                if (removed.isEmpty()) {
                    before = "";
                } else if (left != null) {
                    before = "; " + left;
                } else {
                    before =
                            "; "
                                    + String.join(", ", removed)
                                    + (removed.size() == 1
                                            ? " was removed with its runtime folder, task record"
                                                    + " and reservation"
                                            : " were removed with their runtime folders, task"
                                                    + " records and reservations");
                }
                return "container "
                        + row.name()
                        + " was not removed"
                        + (refused == null ? "" : ": " + refused)
                        + before
                        + "; nothing else has been removed";
            }
            removed.add(row.name());
        }
        return takeRecords(removed);
    }

    /**
     * Takes the runtime folder, task record and reservation of each name whose container was just
     * removed, or was removed outside Porelo. An id a record still names, which podman confirms
     * names no container, is forgotten first, so the removal finishes the name as a start whose
     * container is gone rather than verifying again an identity that names nothing.
     *
     * @param names Names whose containers are confirmed gone.
     * @return Why one name's records were left, or {@code null} when none were.
     */
    private @Nullable String takeRecords(List<String> names) {
        final TaskReservations reservations = new TaskReservations(context);
        for (final String name : names) {
            try {
                for (final Path folder :
                        List.of(
                                context.paths().tasks().containerState(name),
                                context.paths().tasks().taskRecord(name))) {
                    final String recorded = Sidecar.recordedId(folder);
                    if (recorded != null) {
                        reservations.forgetGone(name, recorded);
                    }
                }
                final TaskControl.Stopped removal =
                        new TaskControl(context).remove(name, false, true);
                if (removal.outcome() != TaskControl.Outcome.NOT_A_TASK
                        && (!removal.removed() || !removal.clean())) {
                    final String detail = removal.detail();
                    return "container "
                            + name
                            + " was removed, but its records were not taken: "
                            + (detail == null
                                    ? removal.outcome().name().toLowerCase(Locale.ROOT)
                                    : detail);
                }
                if (Files.exists(
                                context.paths().tasks().containerState(name),
                                LinkOption.NOFOLLOW_LINKS)
                        || Files.exists(
                                context.paths().tasks().taskRecord(name), LinkOption.NOFOLLOW_LINKS)
                        || reservations.protectedNames().contains(name)) {
                    return "container "
                            + name
                            + " was removed, but its runtime folder, task record or reservation"
                            + " is left";
                }
            } catch (IOException | RuntimeException ex) {
                failures.accept("records of container " + name, ex);
                return "container "
                        + name
                        + " was removed, but its records were not taken: "
                        + Clearing.reason(ex);
            }
        }
        return null;
    }

    /**
     * Returns every task name of the project: the listed ones, the unlisted ones whose name is the
     * project's ({@link #ownName}), those whose claim this clear retires, and those whose retired
     * claim names it, read from the claim.
     */
    private SortedSet<String> taskNames(
            String project,
            List<TaskInventory.Task> tasks,
            List<ContainerSummary> unlisted,
            Set<String> retiring)
            throws IOException {
        final SortedSet<String> names = new TreeSet<>();
        tasks.forEach(task -> names.add(task.name()));
        unlisted.stream()
                .filter(row -> ownName(project, row))
                .forEach(row -> names.add(row.name()));
        names.addAll(retiring);
        names.addAll(new TaskReservations(context).retiredNames(project));
        return names;
    }

    /**
     * Whether a task name keeps a hand-in record, a record of files taken out, a build record or a
     * handed-back file.
     */
    private boolean keepsRecords(String name) {
        return HandIns.of(context).recorded(name)
                || TakeOuts.of(context).recorded(name)
                || new TaskBuilds(context.paths().tasks()).recorded(name)
                || TaskResult.named(name)
                        && Files.exists(
                                context.paths().tasks().result(name), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Deletes a task name's hand-in record, record of files taken out, build record and handed-back
     * file, so a later task of the name shows none of them. The events of the files stay in the
     * event log.
     */
    private void forgetRecords(String name) throws IOException {
        HandIns.of(context).forget(name);
        TakeOuts.of(context).forget(name);
        new TaskBuilds(context.paths().tasks()).forget(name);
        if (TaskResult.named(name)) {
            new TaskResult(context.paths()).forget(name);
        }
    }

    private List<Removal> plan(
            String project,
            ProjectSummary summary,
            List<TaskInventory.Task> tasks,
            List<ContainerSummary> unlisted,
            Map<String, String> gone) {
        final List<Removal> removes = new ArrayList<>();
        // First: the claims a forced clear retires, whose containers are gone.
        gone.forEach(
                (container, task) ->
                        removes.add(
                                new Removal(
                                        "CLAIM",
                                        "retired claim of task "
                                                + task
                                                + ": its container is gone")));
        for (final Path mirror : mirrorsOf(project)) {
            removes.add(new Removal("MIRROR", mirror.toString()));
        }
        if (summary.prepared()) {
            removes.add(new Removal("IMAGE", "porelo/" + project));
        }
        if (Files.isDirectory(context.paths().tasks().buildContext(project))) {
            removes.add(
                    new Removal("BUILD", context.paths().tasks().buildContext(project).toString()));
        }
        final Path buildLock = context.paths().tasks().buildContext(project + ".build.lock");
        if (Files.isRegularFile(buildLock) && FileLocks.free(buildLock)) {
            removes.add(new Removal("BUILD", buildLock.toString()));
        }
        if (Files.isRegularFile(context.paths().projects().projectRegistry().resolve(project))) {
            removes.add(
                    new Removal(
                            "REGISTRY",
                            context.paths()
                                    .projects()
                                    .projectRegistry()
                                    .resolve(project)
                                    .toString()));
        }
        for (final Path record : upstreamRecordsOf(project)) {
            removes.add(new Removal("UPSTREAM_RECORD", record.toString()));
        }
        addPlacedRemovals(project, removes);
        if (Files.exists(writtenFile(project)) || Files.isSymbolicLink(writtenPlace(project))) {
            removes.add(new Removal("FILE", writtenPlace(project).toString()));
        }
        tasks.forEach(task -> removes.add(new Removal("TASK", task.name())));
        unlisted.forEach(row -> removes.add(new Removal("TASK", row.name())));
        final SortedSet<String> names;
        try {
            names = taskNames(project, tasks, unlisted, gone.keySet());
        } catch (IOException ex) {
            throw new IllegalStateException("cannot read the retired task names", ex);
        }
        for (final String name : names) {
            if (keepsRecords(name)) {
                removes.add(new Removal("TASK_RECORDS", name));
            }
        }
        return removes;
    }

    private void addPlacedRemovals(String project, List<Removal> removes) {
        final Path clone = context.paths().projects().organizationClone(project);
        if (Files.isDirectory(clone)) {
            removes.add(new Removal("PLACED_CLONE", clone.toString()));
        }
        final Path cloneLock = context.paths().projects().organizationCloneLock(project);
        if (Files.exists(cloneLock)) {
            removes.add(new Removal("PLACED_CLONE", cloneLock.toString()));
        }
    }

    private Path writtenFile(String project) {
        return context.paths().projects().defaultProjectFile(project);
    }

    private Path writtenPlace(String project) {
        return writtenFile(project).resolveSibling("");
    }

    /**
     * Removes the file a person wrote in a project's place. A place that is a link to a checkout
     * goes as a link: what it points at is the person's.
     */
    private void removeWritten(String project) throws IOException {
        final Path place = writtenPlace(project);
        if (Files.isSymbolicLink(place)) {
            Files.delete(place);
            return;
        }
        Files.deleteIfExists(writtenFile(project));
        if (Files.isDirectory(place)) {
            try (var left = Files.list(place)) {
                if (left.findAny().isEmpty()) {
                    Files.delete(place);
                }
            }
        }
    }

    private List<Path> upstreamRecordsOf(String project) {
        final Path upstream = context.paths().projects().upstreamRecords();
        if (!Files.isDirectory(upstream)) {
            return List.of();
        }
        try (var entries = Files.list(upstream)) {
            return entries.filter(Files::isRegularFile)
                    .filter(
                            path -> {
                                final String name = path.getFileName().toString();
                                return name.equals(project) || name.startsWith(project + ".");
                            })
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "cannot read the upstream records under " + upstream, ex);
        }
    }

    private List<String> unreviewedIn(String project) {
        final List<String> waiting = new ArrayList<>();
        for (final Path mirror : mirrorsOf(project)) {
            try {
                for (final String ref :
                        new GitGate(context.runner(), mirror, GateMode.GATEKEEPING, null)
                                .pending()) {
                    // Named by repository, because a bare ref name would be ambiguous the moment a
                    // project has two of them and the person deciding has to know which is at risk.
                    waiting.add(nameOf(mirror) + "/" + ref);
                }
            } catch (RuntimeException ex) {
                // A mirror that cannot be asked is a mirror that may be holding work. Refusing to
                // answer is safer than answering "none": the whole point of this list is to stop a
                // deletion, and an empty one lets it through.
                throw new IllegalStateException("cannot read what is waiting in " + mirror, ex);
            }
        }
        return List.copyOf(waiting);
    }

    /**
     * Returns every mirror this project has, its own repository's first.
     *
     * <p><strong>Read from disk, not from the project file.</strong> Deleting is exactly the moment
     * the file may already be gone or may no longer name a repository whose mirror still holds
     * pushes nobody has reviewed. What decides whether work is at risk has to be what is there.
     *
     * @param project Project name.
     * @return Existing bare mirrors, in a fixed order.
     */
    private List<Path> mirrorsOf(String project) {
        final Path mirrors = context.paths().xdg().data().resolve("mirrors");
        final List<Path> found = new ArrayList<>();
        final Path own = mirrors.resolve(project + ".git");
        if (Files.isDirectory(own)) {
            found.add(own);
        }
        final Path named = mirrors.resolve(project);
        if (Files.isDirectory(named)) {
            try (Stream<Path> entries = Files.list(named)) {
                found.addAll(
                        entries.filter(Files::isDirectory)
                                .filter(path -> path.getFileName().toString().endsWith(".git"))
                                .sorted(Comparator.comparing(Path::toString))
                                .toList());
            } catch (IOException ex) {
                throw new IllegalStateException("cannot read the mirrors under " + named, ex);
            }
        }
        return List.copyOf(found);
    }

    /**
     * Returns the repository name a mirror directory belongs to.
     *
     * @param mirror The bare mirror.
     * @return Its name without the {@code .git}.
     */
    private static String nameOf(Path mirror) {
        final String file = mirror.getFileName().toString();
        return file.endsWith(".git") ? file.substring(0, file.length() - ".git".length()) : file;
    }

    /**
     * Removes a directory only when nothing is in it.
     *
     * @param directory The directory; one that is gone already is fine.
     * @return Whether it is gone; not when it holds something, which stays with it.
     * @throws IOException When it cannot be removed for any reason but what it holds.
     */
    private static boolean deleteIfEmpty(Path directory) throws IOException {
        try {
            Files.deleteIfExists(directory);
            return true;
        } catch (DirectoryNotEmptyException kept) {
            return false;
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (final Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
