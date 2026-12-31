package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.daemon.setup.Blocking;
import org.fuin.porelo.contracts.daemon.setup.Losing;
import org.fuin.porelo.contracts.daemon.setup.TakeOffAnswer;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.jspecify.annotations.Nullable;

/**
 * Says what blocks taking Porelo off this account and what is lost with it, changing nothing.
 *
 * <p>It reads what the account keeps on disk and what podman lists, so it needs neither the daemon
 * nor an open vault. <strong>What it cannot read whole fails it</strong>: an answer that left
 * something out would let that be removed unnamed.
 */
final class AccountTakeOff {

    private static final String MIRROR = ".git";

    /** The only characters the answer's reader takes, as it has no JSON parser. */
    private static final String PLAIN = "[A-Za-z0-9._+:@~/-]+";

    /** What tasks said and printed, below the state folder. */
    private static final List<String> TASK_STATE =
            List.of(
                    "tasks",
                    "results",
                    "given",
                    "sessions",
                    "usage",
                    "work",
                    "clearance",
                    "hand-ins",
                    "taken-files",
                    "take-outs",
                    "builds",
                    "archives",
                    "mail",
                    "mail-archive",
                    "transport",
                    "review-comments",
                    "review-holds",
                    "task-certificates");

    /**
     * What it reads.
     *
     * @param paths Where the account keeps its files.
     * @param vault The vault in use, which {@code PORELO_VAULT} may name.
     * @param runner Runs git on the mirrors.
     * @param containers The account's containers.
     * @param reservations The names its starts claimed.
     * @param account The account's name.
     * @param owner Who has to own a folder for it to be read.
     */
    record Parts(
            PoreloPaths paths,
            Path vault,
            CommandRunner runner,
            TaskContainers containers,
            TaskReservations reservations,
            String account,
            UserPrincipal owner) {

        static Parts of(final PoreloContext context) throws IOException {
            return new Parts(
                    context.paths(),
                    context.paths().vault().vaultFile(),
                    context.runner(),
                    context.containers(),
                    new TaskReservations(context),
                    System.getProperty("user.name", ""),
                    Files.getOwner(Path.of("/proc/self")));
        }
    }

    private final Parts parts;

    AccountTakeOff(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns the account's answer.
     *
     * @return It, with {@code goes}, {@code stays} and {@code undo} empty.
     * @throws IOException When something of the account cannot be read whole.
     */
    TakeOffAnswer answer() throws IOException {
        for (final Path root : roots()) {
            ownFolder(root);
        }
        final List<Blocking> blocks = new ArrayList<>(tasks());
        blocks.addAll(waiting());
        blocks.sort(
                Comparator.comparingInt((Blocking each) -> ORDER.indexOf(each.kind()))
                        .thenComparing(each -> each.toDocument().toString()));
        return TakeOffAnswer.builder()
                .v(1L)
                .blocks(List.copyOf(blocks))
                .lost(lost())
                .goes(List.of())
                .stays(List.of())
                .undo(List.of())
                .build();
    }

    /**
     * Returns the folders that are Porelo's alone in this account, the state folder last: it tells
     * a further run what the tasks held.
     *
     * @return The folders, whether or not they are there.
     */
    List<Path> roots() {
        return List.of(
                parts.paths().xdg().config(),
                parts.paths().xdg().data(),
                parts.paths().xdg().runtime(),
                parts.paths().xdg().state());
    }

    private static final List<String> ORDER =
            List.of(
                    Blocking.KindWords.TASK,
                    Blocking.KindWords.COMMITS,
                    Blocking.KindWords.UNPUSHED);

    /**
     * The tasks that run or whose start or removal is unfinished, and the checkouts of the rest.
     */
    private List<Blocking> tasks() throws IOException {
        final Map<String, ContainerSummary> made = new LinkedHashMap<>();
        parts.containers().poreloTasks().forEach(task -> made.put(task.name(), task));
        final Map<String, ContainerState> states = new HashMap<>();
        for (final IdentityState each : parts.containers().containerStates()) {
            states.put(each.id(), each.state());
        }
        final java.util.Set<String> unfinished =
                new java.util.TreeSet<>(parts.reservations().unfinishedNames());
        // A claimed name whose container is not the one its start made: nobody can say what it is.
        parts.reservations().protectedNames().stream()
                .filter(name -> !made.containsKey(name))
                .forEach(unfinished::add);
        final List<Blocking> blocks = new ArrayList<>();
        for (final String name : unfinished) {
            blocks.add(task(name, made.get(name)));
        }
        for (final ContainerSummary task : made.values()) {
            if (unfinished.contains(task.name())) {
                continue;
            }
            if (states.get(String.valueOf(task.id())) != ContainerState.TERMINAL) {
                blocks.add(task(task.name(), task));
                continue;
            }
            final Blocking open = stopped(task);
            if (open != null) {
                blocks.add(open);
            }
        }
        return blocks;
    }

    private Blocking task(final String container, final @Nullable ContainerSummary made)
            throws IOException {
        final TaskReservations.Owner owner = parts.reservations().owner(container);
        final String task =
                owner != null && !owner.task().isEmpty()
                        ? owner.task()
                        : made != null && made.task() != null ? made.task() : container;
        return entry(Blocking.KindWords.TASK).name(plain(task)).build();
    }

    /**
     * What a stopped task blocks with, or {@code null} for one whose last stop noted that nothing
     * is open, as {@code porelo task remove} judges it. A note that is missing or cannot be read
     * says nothing, so it blocks. One that was given its repositories to read alone holds no
     * commit.
     */
    private @Nullable Blocking stopped(final ContainerSummary task) throws IOException {
        final TaskPaths tasks = parts.paths().tasks();
        final Path state = tasks.containerState(task.name());
        final UnhandedWork.Held held =
                UnhandedWork.read(ownFolder(state) ? state : tasks.taskRecord(task.name()));
        if (ownFolder(tasks.readOnly(task.name()))
                || ownFolder(tasks.repositories(task.name()))
                || held.readable() && !held.anything()) {
            return null;
        }
        final TaskReservations.Owner owner = parts.reservations().owner(task.name());
        final String project =
                owner != null && !owner.project().isEmpty() ? owner.project() : task.project();
        if (project == null) {
            throw new IOException(
                    "no record says which project the task " + task.name() + " is of");
        }
        return entry(Blocking.KindWords.UNPUSHED)
                .project(plain(project))
                .count(held.unpushedCommits() > 0 ? Long.valueOf(held.unpushedCommits()) : null)
                .build();
    }

    /** The commits that wait for a release, in every mirror, whether or not its task is there. */
    private List<Blocking> waiting() throws IOException {
        final List<Blocking> blocks = new ArrayList<>();
        for (final Map.Entry<Path, String> mirror : mirrors().entrySet()) {
            waitingIn(mirror.getKey(), mirror.getValue(), blocks);
        }
        return blocks;
    }

    /** Every mirror, with the project it is of. */
    private Map<Path, String> mirrors() throws IOException {
        final Map<Path, String> mirrors = new LinkedHashMap<>();
        for (final Path each : folders(parts.paths().xdg().data().resolve("mirrors"))) {
            final String name = each.getFileName().toString();
            if (name.endsWith(MIRROR)) {
                mirrors.put(each, name.substring(0, name.length() - MIRROR.length()));
                continue;
            }
            for (final Path repository : folders(each)) {
                if (!repository.getFileName().toString().endsWith(MIRROR)) {
                    throw new IOException(repository + " is no mirror Porelo knows");
                }
                mirrors.put(repository, name);
            }
        }
        return mirrors;
    }

    /**
     * Returns the locks that passing a push on has taken so far, one a branch in every mirror.
     *
     * @return The lock files.
     * @throws IOException When a mirror cannot be read whole.
     */
    List<Path> pushLocks() throws IOException {
        final List<Path> locks = new ArrayList<>();
        for (final Path mirror : mirrors().keySet()) {
            for (final Path each : entries(mirror.resolve(GitGate.HOST_PUSHED))) {
                if (each.getFileName().toString().endsWith(".lock")) {
                    locks.add(each);
                }
            }
        }
        return locks;
    }

    private void waitingIn(final Path mirror, final String project, final List<Blocking> blocks)
            throws IOException {
        final GitGate gate =
                new GitGate(parts.runner(), mirror, GateMode.GATEKEEPING, null)
                        .passedOn(push -> WorkTarget.passesOn(mirror, push));
        for (final GitGate.Unreleased work : gate.unreleased()) {
            blocks.add(
                    entry(Blocking.KindWords.COMMITS)
                            .project(plain(project))
                            .task(plain(work.task()))
                            .count(work.commits())
                            .build());
        }
    }

    private List<Losing> lost() throws IOException {
        final Path data = parts.paths().xdg().data();
        final Path state = parts.paths().xdg().state();
        final List<Losing> lost = new ArrayList<>();
        if (goesWithAFolder(parts.paths().vault().ownVaultFile())
                || goesWithAFolder(parts.vault())) {
            lost.add(losing(Losing.KindWords.VAULT));
        }
        if (holdsAny(parts.paths().xdg().config())) {
            lost.add(losing(Losing.KindWords.SETTINGS));
        }
        if (holdsAny(data.resolve("mirrors"))
                || holdsAny(parts.paths().projects().projectRegistry())
                || holdsAny(parts.paths().projects().organizationProjects())) {
            lost.add(losing(Losing.KindWords.PROJECTS));
        }
        boolean tasks = !parts.containers().poreloTasks().isEmpty();
        for (final String name : TASK_STATE) {
            tasks |= holdsAny(state.resolve(name));
        }
        if (tasks) {
            lost.add(losing(Losing.KindWords.TASKS));
        }
        return List.copyOf(lost);
    }

    /** Whether a file is there and lies, where links lead, in a folder that is removed. */
    private boolean goesWithAFolder(final Path file) throws IOException {
        final Path real;
        try {
            real = file.toRealPath();
        } catch (final NoSuchFileException ex) {
            return false;
        }
        for (final Path root : roots()) {
            if (ownFolder(root) && real.startsWith(root.toRealPath())) {
                return true;
            }
        }
        return false;
    }

    private Blocking.Builder entry(final String kind) throws IOException {
        return Blocking.builder().kind(kind).account(plain(parts.account()));
    }

    private Losing losing(final String kind) throws IOException {
        return Losing.builder().kind(kind).account(plain(parts.account())).build();
    }

    private static String plain(final String text) throws IOException {
        if (!text.matches(PLAIN)) {
            throw new IOException("the answer cannot carry a name with other characters");
        }
        return text;
    }

    private boolean holdsAny(final Path folder) throws IOException {
        return !entries(folder).isEmpty();
    }

    private List<Path> folders(final Path folder) throws IOException {
        final List<Path> folders = new ArrayList<>();
        for (final Path each : entries(folder)) {
            if (!Files.isRegularFile(each, LinkOption.NOFOLLOW_LINKS) && ownFolder(each)) {
                folders.add(each);
            }
        }
        return folders;
    }

    private List<Path> entries(final Path folder) throws IOException {
        if (!ownFolder(folder)) {
            return List.of();
        }
        try (Stream<Path> found = Files.list(folder)) {
            return found.sorted().toList();
        } catch (final java.io.UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    /**
     * Whether a folder is there, as this account's own.
     *
     * @throws IOException When it is a link, no folder, or another account's: what lies there is
     *     not followed, so nobody could say what it holds.
     */
    private boolean ownFolder(final Path folder) throws IOException {
        final PosixFileAttributes found;
        try {
            found =
                    Files.readAttributes(
                            folder, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (final NoSuchFileException ex) {
            return false;
        }
        if (!found.isDirectory()) {
            throw new IOException(folder + " is a link or no folder, and is not followed");
        }
        if (!found.owner().equals(parts.owner())) {
            throw new IOException(folder + " belongs to another account");
        }
        return true;
    }
}
