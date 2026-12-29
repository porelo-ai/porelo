package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.UnattendedGit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Where a task's approved work goes, as its start settled it.
 *
 * <p>Written once, at the start, outside everything the task can reach, with the task and with its
 * waiting work, so it outlives a removed task. Work without a record goes where its repository's
 * entry says.
 *
 * @param kind What it goes into.
 * @param address The checkout's top folder, or the central forge's address without a credential; ""
 *     for {@link Kind#SOURCES}, whose addresses stand in the task's sources.
 * @param branch The branch the start settled, or "" when it is worked out at the approval.
 * @param securityClass The class the start chose: {@code online}, whose work goes on at once, or
 *     {@code guarded}. It decides for a task of {@code default} alone; every other project's file
 *     says its class.
 * @param pullRequest The pull request the task may change code at, or {@code null}.
 */
public record WorkTarget(
        Kind kind,
        String address,
        String branch,
        SecurityClass securityClass,
        @Nullable PullRequest pullRequest) {

    /** What approved work goes into. */
    public enum Kind {
        /** A local checkout, from which the person pushes on. */
        CHECKOUT,

        /** The central forge. */
        FORGE,

        /** The source of each directory, each at its own address. */
        SOURCES
    }

    /**
     * The pull request a task's own commits are meant for.
     *
     * @param url Its address.
     * @param owner Who owns the repository its branch is in, or {@code null} where the forge does
     *     not say it.
     * @param branch The branch it comes from, or {@code null} where the forge does not say it.
     */
    public record PullRequest(String url, @Nullable String owner, @Nullable String branch) {

        /** Refuses a missing address. */
        public PullRequest {
            Objects.requireNonNull(url, "url");
        }

        /**
         * Returns where a person pushes the approved work, for people.
         *
         * @return The sentence's part.
         */
        public String phrase() {
            return "the pull request "
                    + url
                    + (branch == null
                            ? ", whose branch the forge does not say"
                            : ", which comes from "
                                    + branch
                                    + (owner == null ? "" : " in " + owner + "'s repository"));
        }
    }

    /** Durable, host-owned start information. */
    public static final String FILE = "target.json";

    private static final String CLASS = "class";

    private static final String PULL_REQUEST = "pullRequest";

    /**
     * The target of guarded work.
     *
     * @param kind What it goes into.
     * @param address The address.
     * @param branch The branch, or "".
     */
    public WorkTarget(final Kind kind, final String address, final String branch) {
        this(kind, address, branch, SecurityClass.GUARDED);
    }

    /**
     * The target of work at no pull request.
     *
     * @param kind What it goes into.
     * @param address The address.
     * @param branch The branch, or "".
     * @param securityClass The class.
     */
    public WorkTarget(
            final Kind kind,
            final String address,
            final String branch,
            final SecurityClass securityClass) {
        this(kind, address, branch, securityClass, null);
    }

    /**
     * Returns this target for work at a pull request.
     *
     * @param at The pull request, or {@code null} for none.
     * @return A copy.
     */
    public WorkTarget meantFor(final @Nullable PullRequest at) {
        return new WorkTarget(kind, address, branch, securityClass, at);
    }

    /** Refuses a target without the address its kind needs, or of a class that sends nothing. */
    public WorkTarget {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(securityClass, "securityClass");
        if (securityClass == SecurityClass.OFFLINE) {
            throw new IllegalArgumentException("offline work goes nowhere");
        }
        if (kind == Kind.CHECKOUT && securityClass != SecurityClass.GUARDED) {
            throw new IllegalArgumentException("only guarded work comes back into a checkout");
        }
        if (kind == Kind.SOURCES != address.isEmpty()) {
            throw new IllegalArgumentException(
                    "a target names an address unless it is its sources");
        }
        if (kind == Kind.CHECKOUT && !Path.of(address).isAbsolute()) {
            throw new IllegalArgumentException("a checkout is named by its absolute path");
        }
    }

    /**
     * Settles where the work of a new task goes.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param branch The branch its work gets, or "".
     * @param makesCheckout Whether this start makes the checkout from its sources: the only start
     *     whose work goes to them.
     * @return The target, or {@code null} when approved work can go nowhere.
     */
    public static @Nullable WorkTarget ofStart(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String branch,
            final boolean makesCheckout) {
        return makesCheckout && project.securityClass() != SecurityClass.OFFLINE
                ? new WorkTarget(Kind.SOURCES, "", "", project.securityClass())
                : ofEntry(context, project, repository, branch);
    }

    /**
     * Works the target out from a repository's entry, for a start and for work without a record.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param branch The branch, or "".
     * @return The target, or {@code null} when the project is offline or the repository has no
     *     address.
     */
    public static @Nullable WorkTarget ofEntry(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String branch) {
        final String upstream = repository.upstream();
        if (project.securityClass() == SecurityClass.OFFLINE
                || upstream == null
                || upstream.isBlank()) {
            return null;
        }
        return new WorkTarget(
                intoCheckout(context, project, repository) ? Kind.CHECKOUT : Kind.FORGE,
                upstream,
                branch,
                project.securityClass());
    }

    /**
     * Returns a project as an online task of {@code default} runs it.
     *
     * @param project The project as its file says it.
     * @param address The central address the task passes its work on to.
     * @return It, online.
     */
    public static Project online(final Project project, final String address) {
        return project.toBuilder().securityClass(SecurityClass.ONLINE).upstream(address).build();
    }

    /**
     * Returns a project as the task of a push runs it: one of {@code default} in the class its
     * start recorded, and guarded without a record; every other project as its file says.
     *
     * <p>Never asked for a new start, whose class is the one it settles itself: the record may be
     * an earlier task's of the same name.
     *
     * @param context The machine.
     * @param project The project as its file says it.
     * @param repository The repository.
     * @param push The push's name: its task's, or that of an agent's rescued work.
     * @return The project in the task's class.
     * @throws ProjectException When there is a record that cannot be read.
     */
    public static Project classed(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String push) {
        return DefaultProject.is(project.name())
                ? as(project, waiting(GateSupport.mirror(context, project, repository), push))
                : project;
    }

    /**
     * As {@link #classed}, by the task's container instead of its push.
     *
     * @param context The machine.
     * @param project The project as its file says it.
     * @param container The task's container.
     * @return The project in the task's class.
     * @throws ProjectException When there is a record that cannot be read.
     */
    public static Project classedOf(
            final PoreloContext context, final Project project, final String container) {
        return classedOf(context.paths(), project, container);
    }

    /** As {@link #classedOf(PoreloContext, Project, String)}, by the paths its reader has. */
    static Project classedOf(
            final PoreloPaths paths, final Project project, final String container) {
        return DefaultProject.is(project.name())
                ? as(project, recorded(paths, container))
                : project;
    }

    private static Project as(final Project project, final @Nullable WorkTarget kept) {
        if (kept == null || kept.securityClass() != SecurityClass.ONLINE) {
            // Guarded whatever the file would say: only a start makes a task of it online.
            return project.securityClass() == SecurityClass.GUARDED
                    ? project
                    : project.toBuilder().securityClass(SecurityClass.GUARDED).build();
        }
        return online(
                project,
                kept.address().isEmpty()
                        ? Objects.requireNonNullElse(project.upstream(), "")
                        : kept.address());
    }

    /**
     * Returns the record a task keeps with its state, else its durable copy after a restart.
     *
     * @param context The machine.
     * @param container The task's container.
     * @return It, or {@code null} when none is kept.
     * @throws ProjectException When it cannot be read.
     */
    public static @Nullable WorkTarget recorded(
            final PoreloContext context, final String container) {
        return recorded(context.paths(), container);
    }

    private static @Nullable WorkTarget recorded(final PoreloPaths paths, final String container) {
        final WorkTarget live = readFrom(paths.tasks().containerState(container));
        return live != null ? live : readFrom(paths.tasks().taskRecord(container));
    }

    /**
     * Returns the class a task's record names, for a caller that takes none for granted: {@link
     * #recorded} answers guarded for a record without one.
     *
     * @param context The machine.
     * @param container The task's container.
     * @return It, or {@code null} when there is no record or it names no class.
     * @throws ProjectException When the record cannot be read.
     */
    public static @Nullable SecurityClass recordedClass(
            final PoreloContext context, final String container) {
        final Path live = context.paths().tasks().containerState(container);
        final Path state =
                Files.exists(live.resolve(FILE))
                        ? live
                        : context.paths().tasks().taskRecord(container);
        final Map<?, ?> doc = documentIn(state);
        return doc != null && doc.containsKey(CLASS) ? targetIn(doc).securityClass() : null;
    }

    /**
     * Forgets what an earlier task of a container's name recorded, before a new one records its
     * own: a task without a gate records nothing, and is guarded.
     *
     * @param context The machine.
     * @param container The new task's container.
     * @throws IOException When a record cannot be deleted; the start then does not go on.
     */
    public static void forget(final PoreloContext context, final String container)
            throws IOException {
        Files.deleteIfExists(context.paths().tasks().containerState(container).resolve(FILE));
        Files.deleteIfExists(context.paths().tasks().taskRecord(container).resolve(FILE));
    }

    /**
     * Tells whether a task of a mirror recorded that its work goes on at once, so that what it
     * pushed waits for nobody.
     *
     * @param mirror The gate's mirror.
     * @param push The push's name.
     * @return Whether it did; {@code false} for a record that cannot be read, whose work is shown.
     */
    public static boolean passesOn(final Path mirror, final String push) {
        try {
            final WorkTarget kept = waiting(mirror, push);
            return kept != null && kept.securityClass() == SecurityClass.ONLINE;
        } catch (final ProjectException | UncheckedIOException ex) {
            return false;
        }
    }

    /**
     * Tells whether a start on a repository is one in a local checkout, whose approved work comes
     * back into it.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @return Whether it is.
     */
    public static boolean intoCheckout(
            final PoreloContext context, final Project project, final Repository repository) {
        if (project.securityClass() != SecurityClass.GUARDED) {
            return false;
        }
        return repository.made()
                || DefaultProject.is(project.name())
                        && new DefaultProject(context)
                                .usableEntries().stream()
                                        .anyMatch(
                                                entry ->
                                                        entry.name().equals(repository.name())
                                                                && entry.source()
                                                                        == DefaultProject.Source
                                                                                .CHECKOUT);
    }

    /**
     * Returns where waiting work goes: its record, else what its repository's entry says.
     *
     * <p>A named project's file says where its forge is, so a central address that moved since the
     * start is the one used; a record of {@code default} holds as it is.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param push The push's name: its task's, or that of an agent's rescued work.
     * @return The target, or {@code null} when there is neither.
     * @throws ProjectException When there is a record that cannot be read: the work never goes to
     *     another place instead.
     */
    public static @Nullable WorkTarget ofWaiting(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String push) {
        final Path mirror = GateSupport.mirror(context, project, repository);
        final WorkTarget kept = waiting(mirror, push);
        if (kept == null) {
            // Work from before the target was recorded: in a checkout Porelo made, only its
            // sources tell the work of the start that made it.
            return repository.made() && sourced(mirror, push)
                    ? new WorkTarget(Kind.SOURCES, "", "")
                    : ofEntry(context, project, repository, "");
        }
        final String upstream = repository.upstream();
        return kept.kind() == Kind.FORGE
                        && !DefaultProject.is(project.name())
                        && upstream != null
                        && !upstream.isBlank()
                ? new WorkTarget(Kind.FORGE, upstream, kept.branch(), kept.securityClass())
                : kept;
    }

    /**
     * Returns the record kept with waiting work.
     *
     * @param mirror The gate's mirror.
     * @param push The push's name.
     * @return It, or {@code null} when none is kept.
     */
    public static @Nullable WorkTarget waiting(final Path mirror, final String push) {
        final String task = taskOf(push);
        return task.matches(Project.TASK_NAME_PATTERN)
                ? readFrom(GatePaths.taskStart(mirror, task))
                : null;
    }

    /**
     * Returns the task whose work a push is.
     *
     * @param push The push's name: its task's, or that of an agent's rescued work.
     * @return The task's name.
     */
    public static String taskOf(final String push) {
        return push.endsWith(GitGate.RESCUED)
                ? push.substring(0, push.length() - GitGate.RESCUED.length())
                : push;
    }

    private static boolean sourced(final Path mirror, final String push) {
        return push.matches(Project.TASK_NAME_PATTERN)
                && !TaskSources.waiting(mirror, push).all().isEmpty();
    }

    /**
     * Refuses a checkout that is no longer the one the start took: moved, removed, or another one
     * behind a link of its name. The work never goes to another place instead.
     *
     * @param context The machine.
     * @throws GateException When it is not there.
     */
    public void requirePlace(final PoreloContext context) {
        if (kind != Kind.CHECKOUT) {
            return;
        }
        final Path place = Path.of(address);
        final Path top =
                Files.isDirectory(place)
                        ? LocalRepository.topLevel(UnattendedGit.runner(context), place)
                        : null;
        if (top == null || !top.toString().equals(address)) {
            throw new GateException(
                    "the checkout this work goes into is no longer at "
                            + address
                            + "; nothing moved, the work still waits at the gate");
        }
    }

    /** Writes the target where task state is saved for restart and later review. */
    public void writeTo(final Path state) {
        try {
            Files.writeString(state.resolve(FILE), Json.write(document()));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record where the task's work goes", ex);
        }
    }

    private Map<String, Object> document() {
        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("kind", kind.name());
        doc.put("address", address);
        doc.put("branch", branch);
        doc.put(CLASS, securityClass.name().toLowerCase(java.util.Locale.ROOT));
        if (pullRequest != null) {
            final Map<String, Object> at = new LinkedHashMap<>();
            at.put("url", pullRequest.url());
            if (pullRequest.owner() != null) {
                at.put("owner", pullRequest.owner());
            }
            if (pullRequest.branch() != null) {
                at.put("branch", pullRequest.branch());
            }
            doc.put(PULL_REQUEST, at);
        }
        return doc;
    }

    /** Keeps it with pending work, in place of what an earlier task of the name left. */
    public void writeForGate(final Path mirror, final String task) {
        if (!task.matches(Project.TASK_NAME_PATTERN)) {
            throw new ProjectException("the pending work must have a task name");
        }
        final Path record = GatePaths.taskStart(mirror, task);
        try {
            Directories.create(record);
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record where the pending work goes", ex);
        }
        writeTo(record);
    }

    /** Takes back what a start that did not happen kept with the gate. */
    public static void takeBackForGate(final Path mirror, final String task) {
        try {
            Files.deleteIfExists(GatePaths.taskStart(mirror, task).resolve(FILE));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not take back where the work goes", ex);
        }
    }

    /** Reads a record; none is {@code null}, and one that does not read is refused. */
    public static @Nullable WorkTarget readFrom(final Path state) {
        final Map<?, ?> doc = documentIn(state);
        return doc == null ? null : targetIn(doc);
    }

    private static @Nullable Map<?, ?> documentIn(final Path state) {
        final Path file = state.resolve(FILE);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            if (Json.parse(Files.readString(file)) instanceof Map<?, ?> doc) {
                return doc;
            }
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not read where the task's work goes", ex);
        } catch (final JsonException ex) {
            throw unreadable();
        }
        throw unreadable();
    }

    private static WorkTarget targetIn(final Map<?, ?> doc) {
        try {
            if (doc.get("kind") instanceof String kind
                    && doc.get("address") instanceof String address
                    && doc.get("branch") instanceof String branch) {
                return new WorkTarget(
                        Kind.valueOf(kind), address, branch, classIn(doc), pullRequestIn(doc));
            }
        } catch (final IllegalArgumentException ex) {
            throw unreadable();
        }
        throw unreadable();
    }

    /** A record from before a start chose a class is guarded work's. */
    private static SecurityClass classIn(final Map<?, ?> doc) {
        if (!doc.containsKey(CLASS) || "guarded".equals(doc.get(CLASS))) {
            return SecurityClass.GUARDED;
        }
        if ("online".equals(doc.get(CLASS))) {
            return SecurityClass.ONLINE;
        }
        throw unreadable();
    }

    private static @Nullable PullRequest pullRequestIn(final Map<?, ?> doc) {
        if (!doc.containsKey(PULL_REQUEST)) {
            return null;
        }
        if (doc.get(PULL_REQUEST) instanceof Map<?, ?> at && at.get("url") instanceof String url) {
            return new PullRequest(url, textIn(at, "owner"), textIn(at, "branch"));
        }
        throw unreadable();
    }

    private static @Nullable String textIn(final Map<?, ?> doc, final String member) {
        final Object found = doc.get(member);
        if (found == null || found instanceof String) {
            return (String) found;
        }
        throw unreadable();
    }

    private static ProjectException unreadable() {
        return new ProjectException("the record of where the task's work goes cannot be read");
    }
}
