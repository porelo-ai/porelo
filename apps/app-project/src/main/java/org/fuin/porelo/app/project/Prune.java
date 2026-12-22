package org.fuin.porelo.app.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageLookup;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/**
 * Finds what nothing on this machine owns any more, and removes it when asked.
 *
 * <p><strong>Orphaned means, and only means:</strong> a project with no running task, and whose
 * project file is missing - with everything kept for it, its stopped tasks included; what is kept
 * for a task whose container is gone; and an image, a build context or a record named after a
 * project that exists nowhere any more. A running task and a placed project are never orphaned,
 * whatever else is wrong with them; so is a project whose file exists but does not read, since
 * nothing says it is empty.
 *
 * <p><strong>Nothing that holds work is removed without being asked twice.</strong> A mirror with a
 * push nobody reviewed, a stopped task whose workspace may hold work, a mailbox with a message
 * held, refused or not yet sent: each is listed with what it holds and kept, unless {@code
 * includingWork} says otherwise. A project goes through the same {@link ProjectDeletion} {@code
 * unfollow} uses, so the two refuse and remove alike.
 *
 * <p><strong>The clearance journal stays:</strong> it is the record of what a task was allowed to
 * reach, kept on purpose when a task is removed.
 */
public final class Prune {

    /** What the lock beside a project's build context is called after the project. */
    private static final String BUILD_LOCK = ".build.lock";

    /** The login image and its build context: an agent's, never a project's. */
    static final String LOGIN = "porelo-login";

    /**
     * How long what is kept for a task must have been left alone before it counts as left over. A
     * task's mailbox and state are made before its container is, so a prune while a task starts
     * would otherwise take them.
     */
    static final java.time.Duration SETTLED = java.time.Duration.ofMinutes(15);

    /**
     * One thing found.
     *
     * @param kind {@code PROJECT}, {@code TASK}, {@code IMAGE}, {@code BUILD}, {@code RECORD},
     *     {@code VAULT} or {@code SOCKET}.
     * @param name What it is called: a project, a container, an image, a path or a vault entry.
     * @param what What of it goes, or would go, as a person recognises it.
     * @param holds What it holds that nobody has looked at, or "" when nothing; non-empty means it
     *     is kept.
     */
    public record Item(String kind, String name, List<String> what, String holds) {

        /**
         * Constructor with a defensive copy.
         *
         * @param kind What it is.
         * @param name What it is called.
         * @param what What of it goes.
         * @param holds What it holds, or "".
         */
        public Item {
            what = List.copyOf(what);
        }

        /**
         * Returns this as plain values, for a wire.
         *
         * @return The item.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("kind", kind);
            map.put("name", name);
            map.put("what", what);
            map.put("holds", holds);
            return map;
        }
    }

    /**
     * What a prune found, and did.
     *
     * @param applied Whether anything was removed, or this is what would be.
     * @param removes What goes, or went.
     * @param keeps What was found and kept because it holds work, or could not be removed.
     * @param unchecked What could not be looked at, and why.
     */
    public record Result(
            boolean applied, List<Item> removes, List<Item> keeps, List<String> unchecked) {

        /**
         * Constructor with defensive copies.
         *
         * @param applied Whether anything was removed.
         * @param removes What goes.
         * @param keeps What is kept.
         * @param unchecked What was not looked at.
         */
        public Result {
            removes = List.copyOf(removes);
            keeps = List.copyOf(keeps);
            unchecked = List.copyOf(unchecked);
        }

        /**
         * Returns whether anything at all was found.
         *
         * @return {@code true} when something goes or is kept.
         */
        public boolean found() {
            return !removes.isEmpty() || !keeps.isEmpty();
        }

        /**
         * Returns this as plain values, for a wire.
         *
         * @return The result.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("applied", applied);
            map.put("removes", removes.stream().map(Item::asMap).toList());
            map.put("keeps", keeps.stream().map(Item::asMap).toList());
            map.put("unchecked", unchecked);
            return map;
        }
    }

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context This machine.
     */
    public Prune(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Finds what nothing owns any more, and removes it when {@code apply} says so.
     *
     * @param apply Remove it; otherwise only say what would go.
     * @param includingWork Remove what holds work too.
     * @return What was found, and what became of it.
     */
    public Result run(final boolean apply, final boolean includingWork) {
        try {
            return new TaskReservations(context).locked(() -> runLocked(apply, includingWork));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("Cannot check task reservations", ex);
        }
    }

    private Result runLocked(final boolean apply, final boolean includingWork) throws IOException {
        final List<Item> removes = new ArrayList<>();
        final List<Item> keeps = new ArrayList<>();
        final List<String> unchecked = new ArrayList<>();

        final List<ProjectSummary> projects = new ProjectInventory(context).projects();
        final Set<String> claimedProjects = new TaskReservations(context).projects();
        final Set<String> running = new LinkedHashSet<>(claimedProjects);
        for (final TaskInventory.Task task : new TaskInventory(context).tasks()) {
            if (task.running() && task.project() != null) {
                running.add(task.project());
            }
        }
        // And a running container the task list does not show, by its project label: no record
        // verifies it, and a project clear would stop it, so its project is never orphaned.
        for (final ContainerSummary row : context.containers().taskCandidates()) {
            final String label = row.project();
            if (row.running() && label != null && !label.isBlank()) {
                running.add(label);
            }
        }
        final Set<String> remaining = new TreeSet<>(claimedProjects);
        final Set<String> placed = placed();
        for (final ProjectSummary project : projects) {
            if (!orphaned(project, running) || placed.contains(project.name())) {
                remaining.add(project.name());
                continue;
            }
            final Item item = project(project.name(), apply, includingWork);
            if (item.holds().isEmpty()) {
                removes.add(item);
            } else {
                keeps.add(item);
                remaining.add(project.name());
            }
        }

        final Set<String> containers = new LinkedHashSet<>(context.containers().poreloContainers());
        containers.addAll(new TaskReservations(context).protectedNames());
        for (final String container : goneTasks(containers)) {
            final Item item = task(container, apply, includingWork);
            (item.holds().isEmpty() ? removes : keeps).add(item);
        }
        pinnedRepositories(containers, apply, removes, keeps);
        lookupSockets(apply, removes, keeps);
        // What a project's removal already named is not named again on its own.
        final Set<String> named = new java.util.HashSet<>();
        removes.stream()
                .filter(item -> "PROJECT".equals(item.kind()))
                .forEach(item -> named.addAll(item.what()));
        images(remaining, named, apply, removes, keeps, unchecked);
        records(remaining, named, apply, removes, keeps);
        vault(containers, remaining, apply, removes, unchecked);
        return new Result(apply, removes, keeps, unchecked);
    }

    /**
     * Returns whether a project is orphaned: no task of it running, and no file, or a file that
     * names no repository. A file that exists but does not read is not a missing one: such a
     * project is never orphaned, since nothing says it is empty.
     *
     * @param project The project as the inventory lists it.
     * @param running The projects that have a running task.
     * @return {@code true} when nothing owns it any more.
     */
    public static boolean orphaned(final ProjectSummary project, final Set<String> running) {
        return !DefaultProject.is(project.name())
                && !project.carried()
                && project.hostState() == null
                && !running.contains(project.name())
                && project.fileError() == null
                && (project.file() == null || project.repositories().isEmpty());
    }

    /** What a start placed stays until its project is removed, with a file to read or without. */
    private Set<String> placed() {
        try {
            return Set.copyOf(OrganizationProjects.of(context).names());
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private Item project(final String name, final boolean apply, final boolean includingWork) {
        final List<String> what = new ArrayList<>();
        // What 'remove' would refuse for a stopped task, asked before rather than learnt from a
        // refusal halfway: a preview has to say what the real run will do. Grouped by what is held,
        // so nine tasks nobody recorded are one sentence and nine names, not nine sentences.
        final Map<String, List<String>> work = new LinkedHashMap<>();
        for (final TaskInventory.Task task : new TaskInventory(context).tasks()) {
            if (name.equals(task.project())) {
                final String held = workspaceOf(task.name());
                if (!held.isEmpty()) {
                    work.computeIfAbsent(held, reason -> new ArrayList<>()).add(task.name());
                }
            }
        }
        if (!work.isEmpty() && !includingWork) {
            final List<String> said = new ArrayList<>();
            final List<String> tasks = new ArrayList<>();
            work.forEach(
                    (reason, names) -> {
                        said.add(
                                names.size() == 1
                                        ? "a stopped task: " + reason
                                        : names.size() + " stopped tasks: " + reason);
                        tasks.addAll(names);
                    });
            return new Item("PROJECT", name, tasks, String.join("; ", said));
        }
        final ProjectDeletion.Result result =
                new ProjectDeletion(context).delete(name, !apply, includingWork);
        result.removes()
                .forEach(
                        removal ->
                                what.add(
                                        removal.kind()
                                                        .toLowerCase(java.util.Locale.ROOT)
                                                        .replace('_', ' ')
                                                + " "
                                                + removal.what()));
        return switch (result.outcome()) {
            case DELETED, PREVIEWED -> new Item("PROJECT", name, what, "");
            case HOLDS_WORK ->
                    new Item(
                            "PROJECT",
                            name,
                            what,
                            result.unreviewed().isEmpty()
                                    ? String.valueOf(result.detail())
                                    : "pushes nobody reviewed: "
                                            + String.join(", ", result.unreviewed()));
            default -> new Item("PROJECT", name, what, "not removed: " + result.detail());
        };
    }

    /**
     * Says what a stopped task's workspace may hold, as {@code task remove} judges it.
     *
     * @param container The task.
     * @return "" when it is known to hold nothing; otherwise what.
     */
    private String workspaceOf(final String container) {
        final Path state = context.paths().tasks().containerState(container);
        final UnhandedWork.Held held =
                UnhandedWork.read(
                        Files.isDirectory(state)
                                ? state
                                : context.paths().tasks().taskRecord(container));
        if (!held.readable()) {
            return "no record of what their workspace holds";
        }
        final String phrase = held.phrase();
        return phrase == null ? "" : "their workspace holds " + phrase;
    }

    /**
     * Returns every task something is kept for while its container is gone.
     *
     * @param containers The containers that exist.
     * @return Container names, sorted.
     */
    private Set<String> goneTasks(final Set<String> containers) {
        final Set<String> gone = new TreeSet<>();
        for (final Path directory :
                List.of(
                        directoryOf(context.paths().tasks().taskRecord("x")),
                        directoryOf(context.paths().messaging().mailbox("x")),
                        directoryOf(context.paths().tasks().sessionRecord("x")),
                        directoryOf(context.paths().tasks().result("x")),
                        directoryOf(context.paths().tasks().containerState("x")))) {
            for (final String name : names(directory)) {
                if (ContainerName.isTask(name)
                        && !containers.contains(name)
                        && !elseInRuntime(directory, name)) {
                    gone.add(name);
                }
            }
        }
        gone.removeIf(name -> !settled(name));
        return gone;
    }

    /**
     * Lists, and removes when asked, every reviewer's served repository whose task left no other
     * trace: a task found by its record, mailbox or state takes its repository with it, so only a
     * repository alone is offered here. A link is never followed, and one made within {@link
     * #SETTLED} may be a pin being served now.
     */
    private void pinnedRepositories(
            final Set<String> containers,
            final boolean apply,
            final List<Item> removes,
            final List<Item> keeps) {
        final Path pinned = directoryOf(context.paths().tasks().pinnedRepository("x"));
        final java.time.Instant before = java.time.Instant.now().minus(SETTLED);
        for (final String entry : names(pinned)) {
            final String container =
                    entry.substring(0, Math.max(0, entry.length() - ".git".length()));
            final Path served = pinned.resolve(entry);
            if (!entry.endsWith(".git")
                    || container.isEmpty()
                    || !Files.isDirectory(served, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || containers.contains(container)
                    || hasTrace(container)
                    || modified(served).isAfter(before)) {
                continue;
            }
            final Item item =
                    new Item(
                            "TASK",
                            container,
                            List.of("served repository of a removed reviewer task"),
                            "");
            if (apply) {
                try {
                    org.fuin.porelo.gate.PinnedRepository.remove(served);
                } catch (IOException | RuntimeException ex) {
                    keeps.add(
                            new Item(
                                    "TASK",
                                    container,
                                    item.what(),
                                    "not removed: " + ex.getMessage()));
                    continue;
                }
            }
            removes.add(item);
        }
    }

    /** Returns whether anything else is kept for a task, which then removes its repository. */
    private boolean hasTrace(final String container) {
        return List.of(
                        context.paths().tasks().taskRecord(container),
                        context.paths().messaging().mailbox(container),
                        context.paths().tasks().sessionRecord(container),
                        context.paths().tasks().result(container),
                        context.paths().tasks().containerState(container))
                .stream()
                .anyMatch(path -> Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    /**
     * Returns whether an entry of the runtime directory is not a task's: a task's runtime state
     * there is a directory, and a file beside it - an agent lookup's socket, for one - is not.
     */
    private boolean elseInRuntime(final @Nullable Path directory, final String name) {
        return directory != null
                && directory.equals(context.paths().xdg().runtime())
                && !Files.isDirectory(
                        directory.resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Lists, and removes when asked, every socket an agent lookup left in the runtime directory
     * whose lookup has ended: untouched for {@link #SETTLED}, and its pid held by no process or by
     * one that started after the socket was made. A lookup lasts seconds, so a younger socket may
     * be one still starting; a process whose start cannot be read is taken for its lookup.
     */
    private void lookupSockets(
            final boolean apply, final List<Item> removes, final List<Item> keeps) {
        final Path runtime = context.paths().xdg().runtime();
        final java.time.Instant before = java.time.Instant.now().minus(SETTLED);
        for (final String name : names(runtime)) {
            final java.util.OptionalLong pid =
                    org.fuin.porelo.agent.api.InstalledAgent.lookupOf(name);
            final Path socket = runtime.resolve(name);
            if (pid.isEmpty()
                    || Files.isDirectory(socket, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            final java.time.Instant made;
            try {
                made =
                        Files.getLastModifiedTime(socket, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                .toInstant();
            } catch (IOException ex) {
                continue;
            }
            if (made.isAfter(before) || madeBy(pid.getAsLong(), made)) {
                continue;
            }
            final Item item =
                    new Item("SOCKET", socket.toString(), List.of("an agent lookup's socket"), "");
            if (apply) {
                try {
                    // The entry itself, never what it points to: a dangling link goes too.
                    Files.deleteIfExists(socket);
                } catch (IOException ex) {
                    keeps.add(
                            new Item(
                                    "SOCKET",
                                    socket.toString(),
                                    item.what(),
                                    "not removed: " + ex.getMessage()));
                    continue;
                }
            }
            removes.add(item);
        }
    }

    /** Returns whether the process holding a pid may be the lookup that made a socket then. */
    private static boolean madeBy(final long pid, final java.time.Instant made) {
        return ProcessHandle.of(pid)
                .map(
                        process ->
                                process.info()
                                        .startInstant()
                                        .map(start -> !start.isAfter(made))
                                        .orElse(true))
                .orElse(false);
    }

    /**
     * Returns whether nothing kept for a task has changed for {@link #SETTLED}.
     *
     * @param container The task.
     * @return {@code true} when it has been left alone long enough to be left over.
     */
    private boolean settled(final String container) {
        final java.time.Instant before = java.time.Instant.now().minus(SETTLED);
        for (final Path path :
                List.of(
                        context.paths().tasks().taskRecord(container),
                        context.paths().messaging().mailbox(container),
                        context.paths().tasks().sessionRecord(container),
                        context.paths().tasks().result(container),
                        context.paths().tasks().containerState(container))) {
            if (!Files.exists(path)) {
                continue;
            }
            try (Stream<Path> tree = Files.walk(path)) {
                if (tree.anyMatch(each -> modified(each).isAfter(before))) {
                    return false;
                }
            } catch (IOException | java.io.UncheckedIOException ex) {
                return false;
            }
        }
        return true;
    }

    private static java.time.Instant modified(final Path path) {
        try {
            return Files.getLastModifiedTime(path).toInstant();
        } catch (IOException ex) {
            // What cannot be read counts as changed just now: when in doubt, it is not left over.
            return java.time.Instant.now();
        }
    }

    private Item task(final String container, final boolean apply, final boolean includingWork) {
        final List<String> what = new ArrayList<>();
        if (Files.isDirectory(context.paths().tasks().taskRecord(container))) {
            what.add("its saved state");
        }
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        if (mailbox.exists()) {
            what.add("its mailbox");
        }
        if (Files.exists(context.paths().tasks().sessionRecord(container))) {
            what.add("its agent session");
        }
        if (Files.isDirectory(context.paths().tasks().containerState(container))) {
            what.add("its runtime directory");
        }
        if (Files.isDirectory(context.paths().tasks().result(container))) {
            what.add("the file it handed back");
        }
        final String held = mailbox.exists() ? mailWork(mailbox) : "";
        if (!held.isEmpty() && !includingWork) {
            return new Item("TASK", container, what, held);
        }
        if (apply) {
            try {
                final TaskReservations reservations = new TaskReservations(context);
                reservations.mutate(
                        container,
                        () -> {
                            reservations.retainBeforeRemoval(container);
                            // Out of its project's conversations as a removal takes it, closing
                            // each it was the last task of.
                            new TaskConversations(context).retire(context, container, null);
                            new TaskState(context).forget(container);
                            new TaskSession(context).forget(container);
                            deleteTree(context.paths().tasks().containerState(container));
                            mailbox.delete(context.limits());
                            new TaskGuide(context.paths(), container).delete();
                            new TaskRepositories(context.paths(), container).delete();
                            org.fuin.porelo.gate.PinnedRepository.remove(
                                    context.paths().tasks().pinnedRepository(container));
                            new TaskGiven(context.paths()).forget(container);
                            new TaskResult(context.paths()).forget(container);
                            reservations.retire(container);
                            return Boolean.TRUE;
                        });
            } catch (IOException | RuntimeException ex) {
                return new Item("TASK", container, what, "not removed: " + ex.getMessage());
            }
        }
        return new Item("TASK", container, what, "");
    }

    /**
     * Says what a mailbox holds that nobody has decided about or that has not gone out yet.
     *
     * @param mailbox The mailbox.
     * @return "" when nothing; otherwise what.
     */
    static String mailWork(final Mailbox mailbox) {
        final List<String> said = new ArrayList<>();
        try {
            final long decided = MessageLookup.all(mailbox).size();
            if (decided > 0) {
                said.add(decided + " message(s) held or refused, waiting for a person");
            }
        } catch (IOException ex) {
            said.add("messages that could not be read: " + ex.getMessage());
        }
        long unsent =
                count(mailbox.outboxNew())
                        + count(mailbox.incoming())
                        + count(mailbox.inbound())
                        + count(mailbox.person());
        for (final String transport : names(mailbox.queue("x").getParent())) {
            unsent +=
                    count(mailbox.queueActive(transport)) + count(mailbox.queueDeferred(transport));
        }
        if (unsent > 0) {
            said.add(unsent + " message(s) not delivered yet");
        }
        return String.join(" and ", said);
    }

    /** What a prune says it left out on a runtime that holds no images of its own. */
    static final String NO_IMAGES =
            "this machine's container runtime holds no images of its own, so no image was looked at";

    private void images(
            final Set<String> remaining,
            final Set<String> named,
            final boolean apply,
            final List<Item> removes,
            final List<Item> keeps,
            final List<String> unchecked) {
        final java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> images =
                context.images();
        if (images.isPresent()) {
            images(images.get(), remaining, named, apply, removes);
        } else {
            // The build contexts below are this machine's own files and go as ever.
            unchecked.add(NO_IMAGES);
        }
        final Path builds = directoryOf(context.paths().tasks().buildContext("x"));
        for (final String entry : names(builds)) {
            // Beside each context lies the lock an image build holds, '<project>.build.lock': a
            // file of the project, never a project of its own name. Read as one, it was offered
            // while a task of the project ran.
            final String key =
                    entry.endsWith(BUILD_LOCK)
                            ? entry.substring(0, entry.length() - BUILD_LOCK.length())
                            : entry;
            // A repository's own image is built in '<project>_<repository>', which is its
            // project's.
            final String project = org.fuin.porelo.core.project.Project.projectOfImage(key);
            final Path lock = builds == null ? null : builds.resolve(key + BUILD_LOCK);
            if (LOGIN.equals(project)
                    || remaining.contains(project)
                    || named.contains("build " + builds.resolve(entry))
                    // An image build of it is under way: nothing of it goes while it is.
                    || lock != null && java.nio.file.Files.exists(lock) && !FileLocks.free(lock)) {
                continue;
            }
            remove(
                    builds.resolve(entry),
                    "BUILD",
                    entry.endsWith(BUILD_LOCK) ? "its build lock" : "its build context",
                    apply,
                    removes,
                    keeps);
        }
    }

    /** Removes the images of the projects that are gone, through the runtime's images. */
    private static void images(
            final org.fuin.porelo.runtime.container.TaskImages images,
            final Set<String> remaining,
            final Set<String> named,
            final boolean apply,
            final List<Item> removes) {
        for (final String image : images.list()) {
            final String project =
                    org.fuin.porelo.core.project.Project.projectOfImage(
                            image.substring("porelo/".length()));
            if (!LOGIN.equals(project)
                    && !remaining.contains(project)
                    && !named.contains("image " + image)) {
                if (apply) {
                    images.remove(image);
                }
                removes.add(new Item("IMAGE", image, List.of("the image"), ""));
            }
        }
    }

    /**
     * Removes what is recorded for a project that exists nowhere any more: upstream distances,
     * moderation, and a transport's state for it.
     */
    private void records(
            final Set<String> remaining,
            final Set<String> named,
            final boolean apply,
            final List<Item> removes,
            final List<Item> keeps) {
        final Path upstream = context.paths().projects().upstreamRecords();
        for (final String file : names(upstream)) {
            if (file.startsWith(".")) {
                // A record's lock or a write in flight: unlinked under its holder, two writers lock
                // two files.
                continue;
            }
            // '<project>' or '<project>.<repository>'; a project's name has no dot.
            final String project = file.contains(".") ? file.substring(0, file.indexOf('.')) : file;
            if (!remaining.contains(project)
                    && !named.contains("upstream record " + upstream.resolve(file))) {
                remove(
                        upstream.resolve(file),
                        "RECORD",
                        "how far it was from its upstream",
                        apply,
                        removes,
                        keeps);
            }
        }
        sweep(
                context.paths().messaging().moderation("x").getParent(),
                ".json",
                "how its peers were moderated",
                remaining,
                apply,
                removes,
                keeps);
        sweep(
                context.paths().messaging().moderation("x").getParent(),
                "",
                "how the peers in its conversations were moderated",
                remaining,
                apply,
                removes,
                keeps);
        // A clone left beside no record: a project the organization no longer names leaves one.
        sweep(
                context.paths().projects().organizationClone("x").getParent(),
                ".git",
                "the clone a start placed",
                remaining,
                apply,
                removes,
                keeps);
        final Path transports = context.paths().xdg().state().resolve("transport");
        for (final String scheme : names(transports)) {
            final Path root = transports.resolve(scheme);
            final String what = "the " + scheme + " conversation's record of it";
            // Each holds a directory for a project, with a file or directory for each conversation.
            for (final String kind :
                    List.of(
                            "chats",
                            "members",
                            "addresses",
                            "displays",
                            "enrolled",
                            "leaves",
                            "taken",
                            "inbound")) {
                sweep(root.resolve(kind), "", what, remaining, apply, removes, keeps);
            }
        }
    }

    /**
     * Removes each entry of a directory named after a project that does not remain.
     *
     * @param directory Where the entries are.
     * @param suffix What follows the project's name in an entry's name; "" for an entry named by it
     *     alone. An entry without it is not one of these and is left alone.
     */
    private static void sweep(
            final @Nullable Path directory,
            final String suffix,
            final String what,
            final Set<String> remaining,
            final boolean apply,
            final List<Item> removes,
            final List<Item> keeps) {
        if (directory == null) {
            return;
        }
        for (final String entry : names(directory)) {
            final Path path = directory.resolve(entry);
            final boolean shaped =
                    suffix.isEmpty()
                            ? Files.isDirectory(path)
                            : entry.endsWith(suffix)
                                    && (Files.isRegularFile(path) || ".git".equals(suffix));
            if (shaped
                    && !remaining.contains(entry.substring(0, entry.length() - suffix.length()))) {
                remove(path, "RECORD", what, apply, removes, keeps);
            }
        }
    }

    /**
     * Removes the vault entries kept for a task that is gone or a project that is: a task's tokens
     * and a transport's secrets for either. A locked vault is said, not guessed at.
     */
    private void vault(
            final Set<String> containers,
            final Set<String> remaining,
            final boolean apply,
            final List<Item> removes,
            final List<String> unchecked) {
        if (!context.vault().exists()) {
            return;
        }
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty()) {
            unchecked.add(
                    "the vault is locked, so what it keeps for tasks and projects that are gone was not looked"
                            + " at; 'porelo vault unlock' and ask again");
            return;
        }
        final Set<String> gone = new TreeSet<>();
        try {
            for (final String name : context.vault().read(opener.get()).keySet()) {
                if (orphanedVaultEntry(name, containers, remaining)) {
                    gone.add(name);
                }
            }
            if (apply && !gone.isEmpty()) {
                context.vault()
                        .update(
                                opener.get(),
                                entries -> {
                                    // The containers are asked again under the vault's lock: a task
                                    // that started since the prune listed them has kept its tokens
                                    // by now, and they are not a gone task's.
                                    final Set<String> exist =
                                            new LinkedHashSet<>(
                                                    context.containers().poreloContainers());
                                    try {
                                        exist.addAll(
                                                new TaskReservations(context).protectedNames());
                                    } catch (IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                    gone.clear();
                                    for (final String name : entries.keySet()) {
                                        if (orphanedVaultEntry(name, exist, remaining)) {
                                            gone.add(name);
                                        }
                                    }
                                    final Map<String, VaultEntry> updated =
                                            new LinkedHashMap<>(entries);
                                    updated.keySet().removeAll(gone);
                                    return updated;
                                });
            }
        } catch (VaultException ex) {
            unchecked.add("the vault could not be read or written: " + ex.getMessage());
            return;
        }
        gone.forEach(name -> removes.add(new Item("VAULT", name, List.of("the vault entry"), "")));
    }

    private boolean orphanedVaultEntry(String name, Set<String> containers, Set<String> remaining) {
        return orphanedEntry(name, containers, remaining)
                && (!name.startsWith(TaskSecrets.PREFIX)
                        || new TaskReservations(context).retired(TaskSecrets.owner(name)));
    }

    /**
     * Returns whether a vault entry belongs to a task or project that is gone.
     *
     * @param name The entry.
     * @param containers The containers that exist.
     * @param remaining The projects that stay.
     * @return {@code true} for {@code task/<gone>/…}, {@code transport/<scheme>/task/<gone>} and
     *     {@code transport/<scheme>/project/<gone>/<conversation>}.
     */
    static boolean orphanedEntry(
            final String name, final Set<String> containers, final Set<String> remaining) {
        if (name.startsWith(TaskSecrets.PREFIX)) {
            return !containers.contains(TaskSecrets.owner(name));
        }
        if (name.startsWith(TaskSecrets.TRANSPORT_PREFIX)) {
            final String[] parts = name.split("/");
            if (parts.length == 4 && "task".equals(parts[2])) {
                return !containers.contains(parts[3]);
            }
            if (parts.length == 5 && "project".equals(parts[2])) {
                return !remaining.contains(parts[3]);
            }
        }
        return false;
    }

    private static void remove(
            final Path path,
            final String kind,
            final String what,
            final boolean apply,
            final List<Item> removes,
            final List<Item> keeps) {
        if (apply) {
            try {
                deleteTree(path);
            } catch (IOException ex) {
                // Kept, and said: the next prune finds it again.
                keeps.add(
                        new Item(
                                kind,
                                path.toString(),
                                List.of(what),
                                "not removed: " + ex.getMessage()));
                return;
            }
        }
        removes.add(new Item(kind, path.toString(), List.of(what), ""));
    }

    /**
     * Returns the directory every task's or project's entry of one kind sits in, from the path of
     * one of them.
     *
     * @param one The path of an entry, for any name.
     * @return Its directory.
     */
    private static Path directoryOf(final Path one) {
        return java.util.Objects.requireNonNull(one.getParent(), one::toString);
    }

    private static List<String> names(final @Nullable Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static long count(final Path directory) {
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        try (Stream<Path> entries = Files.list(directory)) {
            // Messages only: a fresh mailbox has directories inside these, and they are not mail.
            return entries.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .count();
        } catch (IOException ex) {
            return 0;
        }
    }

    private static void deleteTree(final Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(root)) {
            for (final Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
