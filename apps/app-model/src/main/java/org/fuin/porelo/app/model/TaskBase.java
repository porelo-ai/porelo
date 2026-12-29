package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.BranchScheme;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.SourceInputs;
import org.jspecify.annotations.Nullable;

/** The branch a task starts from, separate from the branch its work is forwarded to. */
public record TaskBase(String branch, String source, @Nullable Path checkout) {

    /**
     * A starting branch with no checkout behind it.
     *
     * @param branch The branch.
     * @param source Where it was chosen.
     */
    public TaskBase(final String branch, final String source) {
        this(branch, source, null);
    }

    /** The source of a base another task landed, whose branch is the one it landed on. */
    public static final String LANDED = "LANDED";

    /** The source of a base that is the head of the pull request the task goes on in. */
    public static final String PULL_REQUEST = "PULL_REQUEST";

    /**
     * Tells whether the gate keeps the base for the task itself, its branch being in no mirror.
     *
     * @return Whether it does.
     */
    public boolean kept() {
        return LANDED.equals(source) || PULL_REQUEST.equals(source) || tasksBranchCheckedOut();
    }

    /**
     * Tells whether the base is a task's branch the person's checkout stands on.
     *
     * @return Whether it is.
     */
    public boolean tasksBranchCheckedOut() {
        return "CHECKOUT".equals(source) && branch.startsWith("porelo/");
    }

    /**
     * Returns the ref of the mirror this base is read from: a landed one's, a pull request's and a
     * task's branch checked out are kept for the task itself.
     *
     * @param task The task that starts from it.
     * @return The ref in full.
     */
    public String ref(final String task) {
        return kept() ? GitGate.BASE + task : "refs/heads/" + branch;
    }

    /** The source of a base that is the branch the task's work goes to, named with the start. */
    public static final String BRANCH = "BRANCH";

    /**
     * Tells whether a mirror holds a branch.
     *
     * @param context The machine.
     * @param mirror The mirror.
     * @param branch The branch.
     * @return Whether it does.
     */
    public static boolean holds(
            final PoreloContext context, final Path mirror, final String branch) {
        return context.runner()
                .run(
                        Command.of(
                                "git",
                                "-C",
                                mirror.toString(),
                                "rev-parse",
                                "--verify",
                                "--quiet",
                                "refs/heads/" + branch + "^{commit}"))
                .successful();
    }

    /** Durable, host-owned start information. */
    public static final String FILE = "base.json";

    /** Validates a branch before it reaches git or a workspace's environment. */
    public TaskBase {
        if (!BranchScheme.refFormat(branch)) {
            throw new ProjectException(
                    "the starting branch must be a branch name; name one with --from");
        }
    }

    /** Returns an explicit starting branch, or none when the caller names none. */
    public static @Nullable TaskBase named(@Nullable String branch) {
        return branch == null ? null : new TaskBase(branch, "FROM");
    }

    /** Takes the caller's branch only when this checkout is the selected repository. */
    public static @Nullable TaskBase requested(
            PoreloContext context,
            Project project,
            Repository repository,
            Path here,
            @Nullable String from) {
        if (from != null) {
            return named(from);
        }
        final Path top = LocalRepository.topLevel(context.runner(), here);
        if (top == null) {
            return null;
        }
        final String origin =
                context.runner()
                        .run(Command.of("git", "-C", top.toString(), "remote", "get-url", "origin"))
                        .standardOutput()
                        .strip();
        boolean matches =
                RepositoryAddress.sameUpstream(repository.upstream(), top.toString())
                        || RepositoryAddress.sameUpstream(repository.upstream(), origin);
        if (!matches
                && repository.name().equals(project.name())
                && Files.isRegularFile(top.resolve("project.yml"))) {
            matches =
                    context.projectReader()
                            .read(top.resolve("project.yml"))
                            .name()
                            .equals(project.name());
        }
        return matches ? checkedOut(context, top) : null;
    }

    /**
     * Tells whether a mirror's branch holds every commit a checkout's branch of that name has. One
     * git cannot tell about is not.
     *
     * @param context The machine.
     * @param checkout The checkout.
     * @param mirror The mirror.
     * @param branch The branch.
     * @return Whether it does; {@code true} too where the checkout has no such branch.
     */
    static boolean published(
            final PoreloContext context,
            final Path checkout,
            final Path mirror,
            final String branch) {
        final String local = "refs/heads/" + branch;
        final var own =
                context.runner()
                        .run(
                                Command.of(
                                        "git",
                                        "-C",
                                        checkout.toString(),
                                        "rev-parse",
                                        "--verify",
                                        "--quiet",
                                        local + "^{commit}"));
        if (!own.successful() && own.exitCode() != 1) {
            throw new ProjectException(
                    "the starting branch '"
                            + branch
                            + "' of "
                            + checkout
                            + " could not be read, so nothing tells whether it is published: "
                            + own.standardError().strip());
        }
        return !own.successful()
                || context.runner()
                        .run(
                                Command.of(
                                        "git",
                                        "-C",
                                        mirror.toString(),
                                        "merge-base",
                                        "--is-ancestor",
                                        own.standardOutput().strip(),
                                        local))
                        .successful();
    }

    /**
     * Returns the branch checked out in a checkout as the starting branch.
     *
     * @param context The machine.
     * @param top The checkout's top directory.
     * @return It, or {@code null} when git names none.
     * @throws ProjectException When its head is on no branch.
     */
    public static @Nullable TaskBase checkedOut(final PoreloContext context, final Path top) {
        final String name = branchOf(context.runner(), top);
        if (name == null) {
            throw new ProjectException(
                    "your checkout is detached; name a starting branch with --from");
        }
        // A git that names no branch says nothing to choose by; the project and mirror decide.
        // The checkout's place, in memory only: the start brings the mirror up to it.
        return name.isEmpty() ? null : new TaskBase(name, "CHECKOUT", top);
    }

    /**
     * Returns the branch a checkout stands on.
     *
     * @param runner Runs git.
     * @param top The checkout's top folder.
     * @return The branch, or {@code null} when it stands on none.
     */
    public static @Nullable String branchOf(final CommandRunner runner, final Path top) {
        final var symbolic =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                top.toString(),
                                "symbolic-ref",
                                "--quiet",
                                "--short",
                                "HEAD"));
        return symbolic.successful() ? symbolic.standardOutput().strip() : null;
    }

    /**
     * Says why an online start in a checkout that stands on a task's branch is refused: nothing of
     * the checkout is taken for an online task, whose pushes go on unreviewed.
     *
     * @param project The project, in the task's class.
     * @param base The branch the start would take.
     * @return The words, or {@code null} for every other branch and class.
     */
    public static @Nullable String onlineOnATasksBranch(
            final Project project, final @Nullable TaskBase base) {
        if (base == null
                || !base.tasksBranchCheckedOut()
                || project.securityClass() != SecurityClass.ONLINE) {
            return null;
        }
        return "your checkout stands on '"
                + base.branch()
                + "', a task's branch, and an online task starts from what the repository's source"
                + " holds: switch to another branch (git switch), bring the work into it there (git"
                + " merge "
                + base.branch()
                + ") and publish it, or name a branch the source holds with --from";
    }

    /**
     * Settles and verifies the branch after the mirror has refreshed, before a container exists. A
     * task's branch checked out is in no mirror: the start has the gate keep its commit.
     */
    public static @Nullable TaskBase select(
            PoreloContext context, Project project, Path mirror, @Nullable TaskBase requested) {
        TaskBase chosen = requested;
        if (chosen == null && project.baseBranch() != null) {
            chosen = new TaskBase(project.baseBranch(), "PROJECT");
        }
        if (chosen == null) {
            final var head =
                    context.runner()
                            .run(
                                    Command.of(
                                            "git",
                                            "-C",
                                            mirror.toString(),
                                            "symbolic-ref",
                                            "--quiet",
                                            "HEAD"));
            final String ref = head.standardOutput().strip();
            if (!head.successful() || !ref.startsWith("refs/heads/")) {
                throw new ProjectException(
                        "the mirror has no default branch; name one with --from");
            }
            chosen = new TaskBase(ref.substring("refs/heads/".length()), "DEFAULT");
        }
        final String online = onlineOnATasksBranch(project, chosen);
        if (online != null) {
            throw new ProjectException(online);
        }
        if (chosen.tasksBranchCheckedOut()) {
            return chosen;
        }
        final var exists =
                context.runner()
                        .run(
                                Command.of(
                                        "git",
                                        "-C",
                                        mirror.toString(),
                                        "rev-parse",
                                        "--verify",
                                        "refs/heads/" + chosen.branch() + "^{commit}"));
        if (!exists.successful()) {
            final var heads =
                    context.runner()
                            .run(
                                    Command.of(
                                            "git",
                                            "-C",
                                            mirror.toString(),
                                            "for-each-ref",
                                            "--format=%(refname)",
                                            "refs/heads/"));
            if (heads.successful()
                    && heads.standardOutput().isBlank()
                    && !"DEFAULT".equals(chosen.source())) {
                throw new ProjectException(
                        "the repository holds no commit yet, so there is no branch '"
                                + chosen.branch()
                                + "' to start from: commit your work (git commit), publish it to"
                                + " the repository's source and start again");
            }
            if (!heads.successful()
                    || !heads.standardOutput().isBlank()
                    || !"DEFAULT".equals(chosen.source())) {
                throw new ProjectException(missing(context, mirror, chosen.branch()));
            }
        }
        return !exists.successful() ? null : chosen;
    }

    /**
     * Says that a branch is not where the task starts from, which the mirror was just brought up
     * to: a guarded task's checkout, which may not have fetched what the forge has, or an address.
     */
    private static String missing(
            final PoreloContext context, final Path mirror, final String branch) {
        final String source =
                RepositoryAddress.withoutCredential(
                        context.runner()
                                .run(
                                        Command.of(
                                                "git",
                                                "-C",
                                                mirror.toString(),
                                                "config",
                                                "--get",
                                                "remote.origin.url"))
                                .standardOutput()
                                .strip());
        return "there is no branch '"
                + branch
                + "' in "
                + (source.isEmpty() ? "the repository's source" : source)
                + ", where this task starts from: "
                + (SourceInputs.isLocal(source)
                        ? "if only the forge has it, run 'git fetch' there and switch to it"
                        : "publish it there")
                + ", then start again, or name another branch with --from";
    }

    /** Writes the choice where task state is saved for restart and later review. */
    public void writeTo(Path state) {
        try {
            Files.writeString(
                    state.resolve(FILE), Json.write(Map.of("branch", branch, "source", source)));
        } catch (IOException ex) {
            throw new UncheckedIOException("could not record the starting branch", ex);
        }
    }

    /** Keeps the choice with pending work, which outlives a removed task's state. */
    public void writeForGate(Path mirror, String task) {
        final Path record = gateRecord(mirror, task);
        try {
            org.fuin.porelo.wire.Directories.create(record);
            writeTo(record);
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "could not record the pending work's starting branch", ex);
        }
    }

    /** Takes back what {@link #writeForGate} kept for a start that was refused after it. */
    public static void takeBackForGate(final Path mirror, final String task) {
        try {
            Files.deleteIfExists(gateRecord(mirror, task).resolve(FILE));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not take back the starting branch", ex);
        }
    }

    /** Reads the choice retained with a mirror's pending work. */
    public static @Nullable TaskBase waiting(Path mirror, String task) {
        return readFrom(gateRecord(mirror, task));
    }

    private static Path gateRecord(Path mirror, String task) {
        if (!task.matches(Project.TASK_NAME_PATTERN)) {
            throw new ProjectException("the pending work must have a task name");
        }
        return GatePaths.taskStart(mirror, task);
    }

    /** Reads a recorded choice; an invalid record refuses instead of choosing another branch. */
    public static @Nullable TaskBase readFrom(Path state) {
        final Path file = state.resolve(FILE);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            if (Json.parse(Files.readString(file)) instanceof Map<?, ?> doc
                    && doc.get("branch") instanceof String branch
                    && doc.get("source") instanceof String source) {
                return new TaskBase(branch, source);
            }
            throw new ProjectException("the task's starting branch record cannot be read");
        } catch (IOException ex) {
            throw new UncheckedIOException("could not read the starting branch", ex);
        }
    }

    /** Reads live state first, then its durable copy after a restart. */
    public static @Nullable TaskBase recorded(PoreloContext context, String container) {
        final TaskBase live = readFrom(context.paths().tasks().containerState(container));
        return live != null ? live : readFrom(context.paths().tasks().taskRecord(container));
    }

    /**
     * What a task's work is reviewed against when nobody names it.
     *
     * @param ref The ref of the mirror; {@code HEAD} where a task without a record has no branch.
     * @param branch The branch's short name, or {@code null} for a mirror whose HEAD is on none or
     *     on a task's own branch.
     */
    public record Against(String ref, @Nullable String branch) {}

    /** Returns the review base; tasks predating the record retain the mirror's default. */
    public static String reviewAgainst(PoreloContext context, Project project, String task) {
        final TaskIdentity identity = TaskHistory.forPush(context, project.name(), task);
        final TaskBase base = identity == null ? null : recorded(context, identity.container());
        // A rescue is reviewed under a name of its own; its base is its task's.
        return identity == null || base == null ? "HEAD" : base.ref(identity.task());
    }

    /** Refuses a missing recorded base instead of showing only the push's last commit. */
    public static String reviewAgainst(
            PoreloContext context,
            Project project,
            String task,
            org.fuin.porelo.gate.GitGate gate) {
        final Against recorded = recordedAgainst(context, project, task, gate);
        return recorded == null ? "HEAD" : recorded.ref();
    }

    /**
     * Returns what a task's work is reviewed against, with its branch, both from one reading: a
     * mirror whose HEAD moves right after still answers one branch with its own commit.
     *
     * @param context The machine.
     * @param project The project.
     * @param task The pending work's name.
     * @param gate The repository's gate.
     * @return The ref and the branch.
     * @throws ProjectException If the recorded base is gone from the mirror.
     */
    public static Against against(
            final PoreloContext context,
            final Project project,
            final String task,
            final GitGate gate) {
        final Against recorded = recordedAgainst(context, project, task, gate);
        if (recorded != null) {
            return recorded;
        }
        final String branch = defaultBranch(context, gate);
        return new Against(branch == null ? "HEAD" : "refs/heads/" + branch, branch);
    }

    /** What the task's record names, or {@code null} for a task without one. */
    private static @Nullable Against recordedAgainst(
            final PoreloContext context,
            final Project project,
            final String task,
            final GitGate gate) {
        final TaskBase own = waiting(gate.mirror(), task);
        // A rescue outlives its task's records; its base is kept under its task's name.
        final String owner =
                own == null && task.endsWith(GitGate.RESCUED)
                        ? task.substring(0, task.length() - GitGate.RESCUED.length())
                        : task;
        final TaskBase pending = owner.equals(task) ? own : waiting(gate.mirror(), owner);
        final Against found;
        if (pending != null) {
            found = new Against(pending.ref(owner), pending.branch());
        } else {
            final TaskIdentity identity = TaskHistory.forPush(context, project.name(), task);
            final TaskBase base = identity == null ? null : recorded(context, identity.container());
            if (identity == null || base == null) {
                return null;
            }
            found = new Against(base.ref(identity.task()), base.branch());
        }
        if (!gate.resolves(found.ref())) {
            throw new ProjectException(
                    "the recorded starting branch "
                            + found.ref()
                            + " is absent; fetch it before reviewing, or name --against explicitly");
        }
        return found;
    }

    /** The branch a mirror's HEAD names, or none where it is detached or names a task's branch. */
    private static @Nullable String defaultBranch(final PoreloContext context, final GitGate gate) {
        final String name = branchOf(context.runner(), gate.mirror());
        return name == null || name.isEmpty() || gate.taskBranch(name) ? null : name;
    }

    /**
     * Says that a review leaves out work nobody accepted: what is below the base its task was
     * started on is in neither its patch nor its log.
     *
     * @param gate The gate.
     * @param ref What the review compares against, as {@code reviewAgainst} returned it.
     * @param base The commit that ref held.
     * @return The line, or {@code null} for any other base and one accepted or on the main branch.
     */
    public static @Nullable String unacceptedBase(
            final GitGate gate, final String ref, final @Nullable String base) {
        if (base == null || !ref.startsWith(GitGate.BASE) || gate.accepted(base)) {
            return null;
        }
        return "this work starts on "
                + base.substring(0, 12)
                + ", work nobody accepted and not on the main branch; the review does not"
                + " show it";
    }

    /** Returns the source in the start's sentence. */
    public String phrase() {
        return switch (source) {
            case "CHECKOUT" -> "your checkout";
            case "FROM" -> "named with --from";
            case BRANCH -> "the branch its work goes to";
            case LANDED -> "landed by another task";
            case PULL_REQUEST -> "the pull request it goes on in";
            case "PROJECT" -> "base_branch in project.yml";
            default -> "the repository's default branch";
        };
    }
}
