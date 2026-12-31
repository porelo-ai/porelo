package org.fuin.porelo.app.model;

import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.OwnGit;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.account.UnattendedGit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.OwnRepository;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * Builds a gate for a project file, so the gate commands do not each repeat it.
 *
 * <p>Public because the daemon serves the gate as well. The CLI and the interface have to reach
 * identical behavior through the same calls, and a second way of resolving which mirror a project's
 * work is waiting in is how an approval comes to mean two things.
 */
public final class GateSupport {

    /**
     * Merges the commit a person reviewed onto the upstream branch, signed with their own git's
     * key, in a scratch directory removed afterwards.
     *
     * @param gate The gate.
     * @param name The pending push.
     * @param branch The upstream branch.
     * @param reviewed The full id of the commit the person reviewed.
     * @return The pull request's address, or {@code null} without a forge review.
     */
    public static @Nullable String approveSigned(
            org.fuin.porelo.gate.GitGate gate, String name, String branch, String reviewed) {
        final java.nio.file.Path scratch;
        try {
            scratch = java.nio.file.Files.createTempDirectory("porelo-approve-");
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.gate.GateException(
                    "Cannot make a scratch directory to merge in", ex);
        }
        try {
            // A directory of its own inside the scratch one: git init wants to make it.
            return gate.approveSigned(name, branch, scratch.resolve("merge"), reviewed);
        } finally {
            try (java.util.stream.Stream<java.nio.file.Path> walk =
                    java.nio.file.Files.walk(scratch)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(path -> path.toFile().delete());
            } catch (java.io.IOException ex) {
                // A scratch directory left behind in the temp directory harms nothing.
            }
        }
    }

    private GateSupport() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads a project file.
     *
     * @param projectReader The reader, including the caller's placement.
     * @param projectFile The file.
     * @return The project.
     */
    public static Project project(ProjectReader projectReader, Path projectFile) {
        return projectReader.read(projectFile);
    }

    /**
     * Reads a project by name, on a given machine.
     *
     * @param context The machine.
     * @param name The project's name.
     * @return The project.
     * @throws org.fuin.porelo.core.project.ProjectException If there is no such project.
     */
    public static Project byName(PoreloContext context, String name) {
        return context.projectReader().read(ProjectSource.require(context, name));
    }

    static Path mirror(PoreloContext context, Project project) {
        return mirror(context, project, project.ownRepository());
    }

    /**
     * Returns where one repository of a project keeps its mirror.
     *
     * <p><strong>The project's own repository keeps the path it has always had.</strong> A mirror
     * is not a cache - it holds pushes nobody has reviewed yet - so moving one is not a rename but
     * a thing that can lose somebody's work. The repositories a project names are new, so they can
     * be put where they belong from the start, one directory down.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository One of its repositories.
     * @return Path to the bare mirror, which need not exist yet.
     */
    public static Path mirror(PoreloContext context, Project project, Repository repository) {
        return mirror(context, project.name(), repository.name());
    }

    /**
     * Returns where one repository of a project keeps its mirror, by their names, for a reader that
     * has no project file at hand - a task's labels name both.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param repository The repository's name, or {@code null} for the project's own.
     * @return Path to the bare mirror, which need not exist yet.
     */
    public static Path mirror(PoreloContext context, String project, @Nullable String repository) {
        return mirror(context.paths(), project, repository);
    }

    /** Returns a repository's mirror using the paths supplied by its reader. */
    public static Path mirror(
            org.fuin.porelo.app.kernel.PoreloPaths paths,
            String project,
            @Nullable String repository) {
        // The machine the command was given, never this process's own: a command that asked for the
        // real account here wrote mirrors there from every test that gave it another.
        final Path mirrors = paths.xdg().data().resolve("mirrors");
        return repository == null || repository.equals(project)
                ? mirrors.resolve(project + ".git")
                : mirrors.resolve(project).resolve(repository + ".git");
    }

    /**
     * Builds a project's gate.
     *
     * @param context The machine.
     * @param project The project.
     * @param upstream Where to forward approved work, or {@code null} for the project's own.
     * @return Gate.
     */
    public static GitGate gate(PoreloContext context, Project project, @Nullable String upstream) {
        return gate(context, project, project.ownRepository(), upstream, null);
    }

    /**
     * Builds a gate, resolving where it forwards to and what it is first seeded from.
     *
     * @param context The machine.
     * @param project The project.
     * @param upstream Value of {@code --upstream}, or {@code null}.
     * @param seed Repository to seed an empty mirror from, or {@code null}.
     * @return Gate.
     */
    public static GitGate gate(
            PoreloContext context,
            Project project,
            @Nullable String upstream,
            @Nullable String seed) {
        return gate(context, project, project.ownRepository(), upstream, seed);
    }

    /**
     * Builds the gate of one repository of a project.
     *
     * <p>Each repository has its own mirror and therefore its own gate, its own review branch and
     * its own answer to <em>"what is waiting for review"</em>. That is the whole reason a task
     * works on exactly one of them.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository Which of its repositories this gate serves.
     * @param upstream Value of {@code --upstream}, or {@code null} for the repository's own.
     * @param seed Repository to seed an empty mirror from, or {@code null}.
     * @return Gate.
     */
    public static GitGate gate(
            PoreloContext context,
            Project project,
            Repository repository,
            @Nullable String upstream,
            @Nullable String seed) {
        return gate(
                context,
                project,
                repository,
                upstream,
                seed,
                context.paths().hostDirectory().resolve("forge.conf"));
    }

    /**
     * Builds a gate using the host's given forge configuration.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param upstream The explicit upstream, or {@code null}.
     * @param seed The seed, or {@code null}.
     * @param forgeConf Where the host names its forge.
     * @return The gate, opening pull requests only on that forge.
     */
    public static GitGate gate(
            PoreloContext context,
            Project project,
            Repository repository,
            @Nullable String upstream,
            @Nullable String seed,
            Path forgeConf) {
        return gate(
                context, project, repository, upstream, seed, forgeConf, HostCentral.ATTRIBUTES);
    }

    /** For a test whose host's files are its own account's, read as root's. */
    static GitGate gate(
            PoreloContext context,
            Project project,
            Repository repository,
            @Nullable String upstream,
            @Nullable String seed,
            Path forgeConf,
            RootOwnedFile.Attributes attributes) {
        // The host's files of its projects sit beside its forge's.
        final String offHost =
                new HostForgeAddress(
                                forgeConf,
                                forgeConf.resolveSibling("organization/projects"),
                                attributes)
                        .refusal(project, repository.name(), upstream);
        if (offHost != null && upstream != null) {
            throw new org.fuin.porelo.core.project.ProjectException(offHost);
        }
        final String forwardTo =
                upstream != null
                        ? RepositoryAddress.withoutCredential(upstream)
                        : repository.upstream();
        // The mode follows the project's security class, so an offline project cannot be talked
        // into forwarding by a command-line flag. The class describes the box, and the box does not
        // change with which repository is open in it. Attached here rather than at ten call sites:
        // this is the factory that means "the gate on this machine", and every command that has one
        // may end up forwarding through it. A repository that needs no credential - a local path, a
        // public URL - takes nothing out of the vault, so this costs nothing where it is not
        // needed.
        final GitGate gate =
                new GitGate(
                                unattended(context),
                                mirror(context, project, repository),
                                GateMode.of(project.securityClass()),
                                forwardTo,
                                forwardTo != null ? forwardTo : seed)
                        .using(
                                new HostForgeLending(
                                        context,
                                        new VaultGitCredentials(
                                                context, project.name() + "-" + repository.name()),
                                        forgeConf))
                        .taskBranches(project.branchScheme(repository.name()))
                        // An approval's forward waits for the forge as long as a push an online
                        // task passes on does.
                        .passingOnWithin(project.limits().passOn())
                        .limitedBy(context.limits())
                        // The lock the host's pass-on holds, the same way, so one process waits
                        // for the other and this one's threads for each other.
                        .lockingHostPushes(
                                (lock, locked) ->
                                        org.fuin.porelo.app.account.FileLocks.holding(
                                                lock,
                                                () -> {
                                                    locked.run();
                                                    return Boolean.TRUE;
                                                }))
                        .lockingRefreshes(
                                (lock, locked) -> {
                                    // Waited for as long as it takes, and until the thread is
                                    // interrupted: the wait of a stopped start ends.
                                    if (org.fuin.porelo.app.account.FileLocks.holdingWithin(
                                                    lock,
                                                    java.time.Duration.ofDays(1),
                                                    context.limits(),
                                                    () -> {
                                                        locked.run();
                                                        return Boolean.TRUE;
                                                    })
                                            .isEmpty()) {
                                        throw new java.io.IOException(
                                                "another start still refreshes this mirror");
                                    }
                                });
        if (DefaultProject.is(project.name())) {
            // Its tasks choose their class one by one, and an online one's push waits for nobody.
            gate.passedOn(push -> WorkTarget.passesOn(gate.mirror(), push));
        }
        if (offHost != null) {
            // A task started before the host stopped carrying it can still be looked at, rejected
            // and removed; only its forwarding is refused.
            gate.refusingForward(offHost);
        }
        if (forwardTo != null && HostForgeLending.onTheForge(forwardTo, forgeConf)) {
            gate.pullRequests(
                    new HostPullRequests(
                            forwardTo,
                            task -> new TaskSecrets(context).forgeToken(project.name(), task),
                            HostReview.installed(context, forgeConf)));
        }
        return gate;
    }

    /**
     * Builds the gate a push waits at, forwarding where the push's start settled.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param push The push's name.
     * @param upstream The address a person typed, which wins, or {@code null}.
     * @return The gate.
     */
    public static GitGate gateOf(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String push,
            final @Nullable String upstream) {
        final WorkTarget target =
                upstream == null ? WorkTarget.ofWaiting(context, project, repository, push) : null;
        final GitGate gate =
                gate(
                        context,
                        WorkTarget.classed(context, project, repository, push),
                        target == null || target.kind() == WorkTarget.Kind.SOURCES
                                ? repository
                                : repository.reachedAt(target.address()),
                        upstream,
                        null);
        return target != null && target.kind() == WorkTarget.Kind.CHECKOUT
                ? gate.intoCheckout()
                : gate;
    }

    /**
     * Returns what reaches one repository's upstream: the gate's own refresh and forward, and the
     * measurement of how far its mirror is behind, all lend the same.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param repository The repository's name.
     * @return The credentials, read from the vault for each command.
     */
    public static org.fuin.porelo.gate.GitCredentials credentials(
            PoreloContext context, String project, String repository) {
        return new HostForgeLending(
                context,
                new VaultGitCredentials(context, project + "-" + repository),
                context.paths().hostDirectory().resolve("forge.conf"));
    }

    /**
     * Lends the person's own credential for an address that belongs to no project file.
     *
     * @param context The machine.
     * @param label Names the credential's agent socket, so two uses cannot collide.
     * @return It, with the person's credential for each address's own host.
     */
    public static org.fuin.porelo.gate.GitCredentials lending(
            final PoreloContext context, final String label) {
        return HostForgeLending.around(context, new VaultGitCredentials(context, label));
    }

    /**
     * Adds what keeps a connection of git from waiting without end or asking.
     *
     * @param context The machine.
     * @param lent The variables a credential lent.
     * @return Them, and those.
     */
    public static java.util.Map<String, String> bounded(
            final PoreloContext context, final java.util.Map<String, String> lent) {
        return UpstreamProbe.bounded(lent, context.limits());
    }

    /**
     * Returns the unattended git for the gate's work, whose callers take a signer that is not there
     * as any other failure of the gate.
     */
    static CommandRunner unattended(final PoreloContext context) {
        final CommandRunner git = UnattendedGit.runner(context);
        return command -> {
            try {
                return git.run(command);
            } catch (final UnattendedGit.Unavailable ex) {
                throw new GateException(String.valueOf(ex.getMessage()), ex);
            }
        };
    }

    /**
     * Reads what the person's own git says of them.
     *
     * @param context The machine.
     * @return It.
     */
    public static OwnGit ownGit(final PoreloContext context) {
        return UnattendedGit.own(context);
    }

    /**
     * Builds what asks and reaches the repository a source comes from, without ever waiting for a
     * person.
     *
     * @param context The machine.
     * @param label Names the credential's agent socket, so two commands cannot collide.
     * @param limit How long one command may take.
     * @return It, with the person's credential for each address's own host.
     */
    public static org.fuin.porelo.gate.SourceRemote sources(
            final PoreloContext context, final String label, final java.time.Duration limit) {
        return sources(context, lending(context, label), limit);
    }

    /**
     * As the other, with what is lent.
     *
     * @param context The machine.
     * @param lending What lends the credential for each address.
     * @param limit How long one command may take.
     * @return It.
     */
    public static org.fuin.porelo.gate.SourceRemote sources(
            final PoreloContext context,
            final org.fuin.porelo.gate.GitCredentials lending,
            final java.time.Duration limit) {
        return new org.fuin.porelo.gate.SourceRemote(
                unattended(context),
                lending,
                lent -> bounded(context, lent),
                context.limits().services(limit));
    }

    /**
     * Builds what brings a checkout's subtrees to their sources.
     *
     * @param context The machine.
     * @param remote What reaches the sources.
     * @param checkout The checkout's top level.
     * @param limit How long a merge with the checkout's hooks may take.
     * @return It.
     */
    public static org.fuin.porelo.gate.SubtreePull pulling(
            final PoreloContext context,
            final org.fuin.porelo.gate.SourceRemote remote,
            final Path checkout,
            final java.time.Duration limit) {
        return new org.fuin.porelo.gate.SubtreePull(
                unattended(context), remote, checkout, context.limits().machines(limit));
    }

    /**
     * Returns the key one repository's records are kept under.
     *
     * <p><strong>One key for every per-repository record</strong> - the backups taken of a mirror
     * and the distance last measured from an upstream - because both answer a question about one
     * repository and both were keyed by project while a project was one repository.
     *
     * <p><strong>The project's own repository keeps the project's own key</strong>, for the reason
     * its mirror keeps its own path: what was recorded before repositories existed was this, and a
     * rename would throw it away for nothing. The others are {@code <project>.<repository>}, which
     * cannot collide - both halves are lower-case letters, digits and hyphens, so the dot belongs
     * to neither.
     *
     * @param project Project name.
     * @param repository Repository name.
     * @return A key, safe as a file name.
     */
    public static String recordKey(String project, String repository) {
        return project.equals(repository) ? project : project + "." + repository;
    }

    /**
     * Whether this machine holds a gate's mirror. Only a task's start makes one; a call that only
     * reads or forwards what waits there never clones it from the upstream.
     *
     * @param gate The gate.
     * @return Whether its mirror is there.
     */
    public static boolean holds(GitGate gate) {
        return java.nio.file.Files.isDirectory(gate.mirror().resolve("objects"));
    }

    /**
     * Refuses a call about what waits at a gate whose mirror this machine does not hold.
     *
     * @param gate The gate.
     * @throws org.fuin.porelo.gate.GateException When the mirror is not there.
     */
    public static void held(GitGate gate) {
        if (!holds(gate)) {
            throw new org.fuin.porelo.gate.GateException(
                    "nothing waits at this gate: this machine holds no mirror of the repository;"
                            + " a task's start makes it");
        }
    }

    /**
     * Returns the pushes waiting at a repository's gate that the upstream already has, as the last
     * measurement of the upstream found them: work somebody pushed there by hand, past the gate.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @return Their names under {@code refs/porelo/incoming/}; empty when nothing was measured.
     */
    public static java.util.Set<String> alreadyUpstream(
            PoreloContext context, Project project, Repository repository) {
        return java.util.Set.copyOf(
                new UpstreamRecords(context.paths().projects().upstreamRecords())
                        .get(recordKey(project.name(), repository.name()))
                        .alreadyUpstream());
    }

    /**
     * Returns the repository a command about one task means: the one named, else the one that task
     * worked on.
     *
     * <p>In {@code default} the project's own repository is an empty placeholder, so falling back
     * to it told a person approving a task's work "No upstream is configured for this project" -
     * true of nothing they were looking at. The task's own record says which repository it worked
     * on, so naming the task is enough.
     *
     * @param context The machine.
     * @param project The project.
     * @param named The repository asked for, or {@code null}.
     * @param task The task the command is about.
     * @return The repository.
     */
    public static Repository repository(
            PoreloContext context, Project project, @Nullable String named, String task) {
        if (named != null && !named.isBlank()) {
            return repository(project, named);
        }
        final TaskIdentity identity = TaskHistory.forPush(context, project.name(), task);
        if (identity == null) return OwnRepository.unnamed(project);
        final String container = identity.container();
        for (final TaskInventory.Task each :
                new TaskInventory(TaskInventory.Parts.of(context)).tasks()) {
            if (container.equals(each.name()) && each.repository() != null) {
                final Repository worked = project.repository(each.repository());
                if (worked != null) {
                    return worked;
                }
            }
        }
        // Never the own repository of a project that works elsewhere: no task's work is there to
        // act on.
        return OwnRepository.unnamed(project);
    }

    /**
     * Resolves the repository a command was told to work on, falling back to the project's own. A
     * name is the key the project file gives the repository, else the full name its address ends
     * in, when exactly one repository has it: a person reads full names in the window and the
     * guides.
     *
     * <p><strong>The fallback is not Porelo picking between equals.</strong> These are the commands
     * whose subject is the project <em>file</em> - the gate, the shield, the talk commands - and
     * the project's own repository is the one that file belongs to. Starting a task is the other
     * case: there the repository is what the work is for, nothing points at one, and {@link
     * TaskLaunch} refuses a request that names none rather than reaching this.
     *
     * @param project The project.
     * @param named The key or full name given, or {@code null} when nothing was.
     * @return The repository named, or the project's own when nothing was named.
     * @throws org.fuin.porelo.core.project.ProjectException If no repository, or more than one, has
     *     that name. The message names each by its key and full name.
     */
    public static Repository repository(Project project, @Nullable String named) {
        if (named == null || named.isBlank()) {
            return project.ownRepository();
        }
        final Repository found = project.repository(named);
        if (found != null) {
            return found;
        }
        // A project of one repository keeps its file there, so its own address is that one's too.
        final java.util.List<Repository> matches =
                project.workRepositories().stream()
                        .filter(each -> named.equals(fullName(each)))
                        .toList();
        if (matches.size() == 1) {
            return matches.getFirst();
        }
        if (matches.isEmpty() && named.equals(fullName(project.ownRepository()))) {
            return project.ownRepository();
        }
        if (matches.size() > 1) {
            throw new org.fuin.porelo.core.project.ProjectException(
                    "Repository name '"
                            + named
                            + "' is ambiguous in project '"
                            + project.name()
                            + "': "
                            + String.join(
                                    ", ",
                                    matches.stream().map(GateSupport::repositoryLabel).toList())
                            + ". Choose a repository by its key with -r.");
        }
        throw new org.fuin.porelo.core.project.ProjectException(
                "Project '"
                        + project.name()
                        + "' has no repository '"
                        + named
                        + "'. It works in: "
                        + workableRepositories(project));
    }

    private static @Nullable String fullName(Repository repository) {
        final String address =
                RepositoryAddress.key(
                        repository.central() == null
                                ? repository.upstream()
                                : repository.central());
        return address == null ? null : address.substring(address.lastIndexOf('/') + 1);
    }

    private static String repositoryLabel(Repository repository) {
        final String fullName = fullName(repository);
        return fullName == null ? repository.name() : repository.name() + " (" + fullName + ")";
    }

    private static String workableRepositories(Project project) {
        final java.util.List<String> names =
                project.workRepositories().stream()
                        .filter(each -> !OwnRepository.refused(project, each.name()))
                        .filter(
                                each ->
                                        !DefaultProject.is(project.name())
                                                || !each.name().equals(project.name()))
                        .map(GateSupport::repositoryLabel)
                        .toList();
        return names.isEmpty() ? OwnRepository.worksIn(project) : String.join(", ", names);
    }
}
