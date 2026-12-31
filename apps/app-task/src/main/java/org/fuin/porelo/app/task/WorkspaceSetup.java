package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * The repository the agent works in, and where it came from.
 *
 * <p>Split out of {@code TaskRunCommand} with the other wirings. A workspace is a clone the
 * container makes from Porelo's own mirror, never a directory from the host: what the agent writes
 * stays inside the container until it is pushed through the gate, which is the property the whole
 * review step rests on.
 */
final class WorkspaceSetup {

    private final PoreloContext context;

    private final String task;

    private final @Nullable String upstream;

    /** Which of the project's repositories this task works on, or {@code null} for its own. */
    private final @Nullable String repository;

    /**
     * Constructor with what the run decided.
     *
     * @param context Where podman and the paths come from.
     * @param task Task name, which becomes the ref the agent pushes to.
     * @param upstream Value of {@code --upstream}, or {@code null}.
     */
    WorkspaceSetup(PoreloContext context, String task, @Nullable String upstream) {
        this(context, task, upstream, null);
    }

    /**
     * Constructor naming the repository.
     *
     * @param context Where podman and the paths come from.
     * @param task Task name, which becomes the ref the agent pushes to.
     * @param upstream Value of {@code --upstream}, or {@code null}.
     * @param repository Which repository of the project, or {@code null} for its own.
     */
    /**
     * Why the start must not go on, when the gate holds what an earlier task of this name left; or
     * {@code null}.
     */
    private @Nullable String refusal;

    /** The earlier work of this task's name that waits at the gate, when that is the refusal. */
    private org.fuin.porelo.gate.GitGate.@Nullable Waiting earlierWork;

    /**
     * The next name under which no earlier work waits and no container is, when earlier work is the
     * refusal.
     */
    private @Nullable String freeName;

    /**
     * Returns the next free name for the task, when earlier work of its name is the refusal.
     *
     * @return The name, or {@code null}.
     */
    @Nullable String freeName() {
        return freeName;
    }

    /**
     * Returns why the last {@link #openWorkspace} refused the start, or {@code null}.
     *
     * @return The reason, for the start to say before it creates nothing.
     */
    org.fuin.porelo.gate.GitGate.@Nullable Waiting earlierWork() {
        return earlierWork;
    }

    @Nullable String refusal() {
        return refusal;
    }

    /** The online task's branch at the forge, checked against the upstream when it is opened. */
    private @Nullable String forgeBranch;

    /** The branch the upstream holds already, when that is the refusal. */
    private @Nullable String takenBranch;

    /** Whether the earlier work that is the refusal was rescued from its task. */
    private boolean earlierRescued;

    /**
     * Returns whether the last {@link #openWorkspace} refused the start for rescued work, which
     * waits under the task's name with {@link org.fuin.porelo.gate.GitGate#RESCUED} after it.
     *
     * @return Whether it did.
     */
    boolean earlierRescued() {
        return earlierRescued;
    }

    /** Whether the start names landed work, which becomes the base of every push of its name. */
    private @Nullable LandedBase landedWork;

    /**
     * Sets the work another task landed that the start names.
     *
     * @param named The work, or {@code null} when the start names none.
     */
    void onLandedWork(final @Nullable LandedBase named) {
        this.landedWork = named;
    }

    /** Whether the start goes on in a pull request, whose branch the upstream holds already. */
    private boolean goesOn;

    /**
     * Says whether the start goes on in a pull request.
     *
     * @param inPullRequest Whether it does.
     */
    void goingOn(final boolean inPullRequest) {
        this.goesOn = inPullRequest;
    }

    /** The landed work the last {@link #openWorkspace} checked, which the start keeps. */
    private org.fuin.porelo.gate.GitGate.@Nullable Landed checkedLanded;

    /** Why the last {@link #openWorkspace} found the landed work to be none to start on. */
    private org.fuin.porelo.gate.@Nullable LandedBaseRefused landedRefused;

    /**
     * Whether the landed work the start names is there as it expects, or it names none. One it is
     * refused for leaves nothing of an earlier task of its name forgotten: no new task takes it.
     */
    private boolean landedWorkStands(final org.fuin.porelo.gate.GitGate gate) {
        checkedLanded = null;
        landedRefused = null;
        final LandedBase from = landedWork;
        if (from == null) {
            return true;
        }
        try {
            checkedLanded =
                    org.fuin.porelo.gate.GitGate.landedBase(
                            gate.mirror(), task, from.task(), from.branch(), from.commit());
            return true;
        } catch (final org.fuin.porelo.gate.LandedBaseRefused ex) {
            // Said where the base is kept, with its own reason word.
            landedRefused = ex;
            return false;
        }
    }

    /**
     * Keeps the landed work {@link #openWorkspace} checked as the task's base: that commit, however
     * its source moved since.
     *
     * @param gate The task's gate.
     * @return The branch it landed on and the commit.
     * @throws org.fuin.porelo.gate.LandedBaseRefused When the check refused it.
     */
    org.fuin.porelo.gate.GitGate.Landed keepLandedWork(final org.fuin.porelo.gate.GitGate gate) {
        if (landedRefused != null) {
            throw landedRefused;
        }
        final org.fuin.porelo.gate.GitGate.Landed checked =
                java.util.Objects.requireNonNull(
                        checkedLanded, "opening the workspace checks the landed work");
        gate.keepBase(task, checked.commit());
        return checked;
    }

    /**
     * Returns work rescued from an earlier task of the name: a task's gate lets it push its own
     * rescue, so a new task of that name would reach work nobody judged, and a rescue shares its
     * task's base, which the start forgets or replaces.
     */
    private org.fuin.porelo.gate.GitGate.@Nullable Waiting rescuedUnderName(
            final org.fuin.porelo.gate.GitGate gate, final String name) {
        return gate.rescuedWork(name);
    }

    /**
     * Sets the task's branch at the forge, which an online start checks is free before it opens.
     *
     * @param branch The branch, or {@code null} for none.
     */
    void forgeBranch(final @Nullable String branch) {
        this.forgeBranch = branch;
    }

    /**
     * Returns the branch the upstream holds already, when that is why the last {@link
     * #openWorkspace} refused.
     *
     * @return The branch, or {@code null}.
     */
    @Nullable String takenBranch() {
        return takenBranch;
    }

    /** How long this start waited for the upstream's silent host, or {@code null}. */
    private java.time.@Nullable Duration silentFor;

    /**
     * Takes that this start waited for the upstream's host already and got no answer: the next
     * {@link #openWorkspace} does not wait for it a second time.
     *
     * @param limit How long it was waited for, or {@code null} when it answered.
     */
    void silentFor(final java.time.@Nullable Duration limit) {
        this.silentFor = limit;
    }

    WorkspaceSetup(
            PoreloContext context,
            String task,
            @Nullable String upstream,
            @Nullable String repository) {
        this.context = context;
        this.task = task;
        this.upstream = upstream;
        this.repository = repository;
    }

    /**
     * Opens the git gate for this task, unless the caller asked for none.
     *
     * @param wanted Whether this run has a gate at all: a dry run and {@code --no-gate} both mean
     *     no workspace, and neither is this class's decision to read.
     * @return The workspace, or {@code null} when running without a gate.
     */
    @Nullable TaskWorkspace openWorkspace(
            Project project, boolean wanted, PrintWriter out, PrintWriter err) {
        refusal = null;
        takenBranch = null;
        if (!wanted) {
            return null;
        }
        try {
            final Repository chosen = GateSupport.repository(project, repository);
            if (project.securityClass() == org.fuin.porelo.core.project.SecurityClass.OFFLINE
                    && upstream != null) {
                // The host would clone the mirror from it over the network; an offline project
                // never connects.
                err.println(
                        "porelo: '"
                                + project.name()
                                + "' is offline, so it takes no --upstream: nothing connects"
                                + " out for it, not even the host. Bring the repository in as a file with 'porelo gate"
                                + " restore', or start from a checkout of it on this machine.");
                err.flush();
                return null;
            }
            if (project.securityClass() == org.fuin.porelo.core.project.SecurityClass.ONLINE
                    && chosen.upstream() == null
                    && upstream == null) {
                // Online passes every push on at once, which needs somewhere to pass it to. Its
                // gate is the same as a guarded task's: the agent's remote is the gate, and only
                // the host reaches the upstream.
                err.println(
                        "porelo: an online project needs an upstream for '"
                                + chosen.name()
                                + "': its gate passes every push on to it");
                err.flush();
                return null;
            }
            final org.fuin.porelo.gate.GitGate gate =
                    GateSupport.gate(
                            context, project, chosen, upstream, seed(project, chosen, out));
            final java.time.Duration silent = silentFor;
            if (silent != null) {
                gate.leftUnanswered(silent);
            }
            gate.initialize();
            final org.fuin.porelo.gate.GitGate.Waiting pushed = gate.waitingWork(task);
            final org.fuin.porelo.gate.GitGate.Waiting earlier =
                    pushed != null ? pushed : rescuedUnderName(gate, task);
            if (earlier != null) {
                earlierWork = earlier;
                earlierRescued = pushed == null;
                final java.util.List<String> containers = context.containers().poreloContainers();
                for (int n = 2; n < 100 && freeName == null; n++) {
                    final String candidate = task + "-" + n;
                    // Taken under either name: one made before, or one a new task gets.
                    if (gate.waitingWork(candidate) == null
                            && rescuedUnderName(gate, candidate) == null
                            && !containers.contains(
                                    org.fuin.porelo.core.project.ContainerName.of(
                                            project, candidate))
                            && !containers.contains(newName(project, candidate))) {
                        freeName = candidate;
                    }
                }
                // Its work waits for a person, and a new task of the same name would push onto it.
                // An approval is offered only where one can go.
                refusal =
                        earlierWorkRefusal(
                                pushed != null ? task : task + org.fuin.porelo.gate.GitGate.RESCUED,
                                earlier,
                                gate.forwardRefusal() == null,
                                project.name(),
                                chosen.name());
                return null;
            }
            // Both asked before anything is forgotten: a start refused here changes nothing.
            final boolean stands = landedWorkStands(gate);
            final boolean online =
                    project.securityClass() == org.fuin.porelo.core.project.SecurityClass.ONLINE;
            if (online && forgeBranch != null && !goesOn) {
                // In 'default' a branch that is there is gone on from, and work is only added to
                // it. A resume does not come here; the branch is its own.
                final String taken =
                        gate.taken(forgeBranch, OnlineStart.choosesBranch(project, chosen.name()));
                if (taken != null) {
                    takenBranch = forgeBranch;
                    refusal = taken;
                    return null;
                }
            }
            if ((online || gate.passesOn(task)) && stands) {
                // What an earlier task of this name left went on to the upstream long ago; here it
                // would only make the new task's plain push "fetch first", and an agent that
                // followed git's hint pull it into its own.
                try {
                    gate.forget(task);
                } catch (final org.fuin.porelo.gate.GateException.NewerPush ex) {
                    // A start never goes on without its workspace, nor over a push nobody saw.
                    refusal = "'" + task + "' cannot start: " + ex.getMessage();
                    return null;
                }
            }
            // A new task of an earlier one's name has landed nothing, in every class: its row and
            // a reader naming it would take that work for its own. Only where it landed: in a
            // guarded project the earlier task's own ref may hold work nobody reviewed yet. Its
            // base goes too: a push of this task is not judged against what that one started on.
            if (stands) {
                gate.forgetLanded(task);
                gate.forgetBase(task);
            }
            final TaskWorkspace opened =
                    TaskWorkspace.gated(chosen, gate, TaskWorkspace.containerVisibleHost());
            if (!opened.refreshed().isEmpty()) {
                err.println("porelo: " + opened.refreshed());
                err.flush();
            }
            return opened;
        } catch (final org.fuin.porelo.gate.GateException.ShallowSeed ex) {
            // Without its workspace the task would have nothing to work on.
            refusal = "'" + task + "' cannot start: " + ex.getMessage();
            return null;
        } catch (RuntimeException ex) {
            // A task with no workspace is still a useful task - a shell in a hardened box - so this
            // reports and continues rather than refusing to start.
            err.println("porelo: no git gate for this task: " + ex.getMessage());
            final String said = String.valueOf(ex.getMessage());
            if (HostKeys.refusedTheHost(said)) {
                hostKeyHint(said, GateSupport.repository(project, repository), err);
            }
            err.flush();
            return null;
        }
    }

    /**
     * Returns why a start is refused while earlier work of its name waits at the gate, and how to
     * go on.
     *
     * <p>The earlier work's subject is what an agent wrote; escaped, it can neither move the
     * terminal's cursor nor reorder the line a person reads.
     *
     * @param task The task name the start asked for.
     * @param earlier The work that waits.
     * @param approvable Whether an approval can pass it on from here.
     * @param project The project's name, for the approval command.
     * @param repository The repository's name, for the approval command.
     * @return The refusal, safe to print.
     */
    static String earlierWorkRefusal(
            final String task,
            final org.fuin.porelo.gate.GitGate.Waiting earlier,
            final boolean approvable,
            final String project,
            final String repository) {
        return "work of an earlier task called "
                + task
                + " waits at the gate ("
                + earlier.commit()
                + " "
                + TerminalText.line(earlier.subject())
                + "): review it, then "
                + (approvable
                        ? "approve with 'porelo gate approve --project "
                                + project
                                + " --repository "
                                + repository
                                + " --commit "
                                + earlier.commit()
                                + " "
                                + task
                                + "' or "
                        : "")
                + "reject with 'porelo gate reject', or"
                + " start under another name";
    }

    /**
     * Says how to go on when ssh refused a repository's host: never met, or met with another key.
     *
     * <p>Answered as the question it is, as a follow answers it: git's own words name no way on,
     * and a person new to Porelo met them on the first task in 'default' (2026-10-01).
     *
     * @param said What the gate's failure said.
     * @param repository The repository whose upstream was asked.
     * @param err Where the way on is said, when ssh refused the host.
     */
    private static void hostKeyHint(
            final String said, final Repository repository, PrintWriter err) {
        if (!HostKeys.refusedTheHost(said)) {
            return;
        }
        final String host = HostKeys.nameOf(String.valueOf(repository.upstream()));
        err.println(
                "porelo: "
                        + (HostKeys.changed(said)
                                ? host
                                        + " answered with a different key from the one this machine remembers - nothing was"
                                        + " fetched; find out why before trusting it again"
                                : "this machine has never met "
                                        + host
                                        + ", so it stopped rather than deciding for you. See"
                                        + " what it offers with 'porelo credentials trust-host "
                                        + host
                                        + "', confirm one"
                                        + " against what its owner publishes, and start again."));
    }

    /** Who is told how far the fetching of several repositories is. */
    interface RepositoryCount {

        /**
         * Says which repositories are fetched, before the first count.
         *
         * @param names Their names, each once and in order.
         */
        void reading(java.util.List<String> names);

        /**
         * Says how many are done, read or left out: once with none, and after each one.
         *
         * @param done How many are done.
         * @param of How many there are.
         * @param last The one that ended last, or {@code null} for the first count.
         */
        void counted(int done, int of, org.fuin.porelo.app.model.StartSteps.@Nullable Fetched last);
    }

    /**
     * Writes every repository of the project this machine carries, its own among them, into a
     * directory each under {@code into}, as its main stands once its gate brought it up to the
     * upstream; {@code into} is made anew.
     *
     * <p>Each through its gate as a task's workspace is, so a repository is taken wherever this
     * machine takes it and with the credentials it has for it, and an offline project's only from
     * its mirror. A repository that cannot be read is named and left out, one whose upstream could
     * not be asked too, whatever older copy this machine holds: the task reads the newest main or
     * nothing of it. {@link #unanswered()} says whether silent hosts alone left any out.
     *
     * <p>On a host, only what its record of the project says it carries: any other has no copy
     * there to read, so it is never tried, and all of them are named in one line on {@code out}.
     * Off a host, every repository is tried.
     *
     * @param project The project.
     * @param into The directory to write them in; what it held is removed first.
     * @param secrets What checks each for what the project refuses.
     * @param count Who is told how many are done; never for a single one.
     * @param out Where each repository read is said, and those this machine does not carry.
     * @param err Where each one that could not be is said, with why.
     * @return The repositories written, by name, in the project's order.
     * @throws java.io.IOException When files that must not reach the task could not be removed.
     */
    java.util.List<String> readAll(
            Project project,
            java.nio.file.Path into,
            SecretCheck secrets,
            RepositoryCount count,
            PrintWriter out,
            PrintWriter err)
            throws java.io.IOException {
        OrganizationProjects.@Nullable Placed host;
        try {
            host = OrganizationProjects.of(context).host(project.name());
        } catch (java.io.IOException ex) {
            // Which ones it carries cannot be told: each is tried, and one not there says so.
            err.println(
                    "porelo: this host's record of "
                            + project.name()
                            + " does not read, so every repository is tried: "
                            + ex.getMessage());
            host = null;
        }
        final java.util.List<Repository> carried = new java.util.ArrayList<>();
        final java.util.List<String> absent = new java.util.ArrayList<>();
        for (final Repository each : project.allRepositories()) {
            if (host == null || host.carries(project, each)) {
                carried.add(each);
            } else {
                absent.add(each.name());
            }
        }
        if (!absent.isEmpty()) {
            out.println("not on this machine: " + String.join(", ", absent));
        }
        return readAll(project, carried, into, secrets, count, out, err, true);
    }

    /**
     * Writes the repositories asked for, of the project's, into a directory each under {@code
     * into}, as {@link #readAll(Project, java.nio.file.Path, SecretCheck, RepositoryCount,
     * PrintWriter, PrintWriter)} writes every one: for a task made read only on its one repository,
     * that one.
     *
     * @param project The project.
     * @param repositories The repositories to write, in order.
     * @param into The directory to write them in; what it held is removed first.
     * @param secrets What checks each for what the project refuses.
     * @param count Who is told how many are done; never for a single one.
     * @param out Where each repository read is said.
     * @param err Where each one that could not be is said, with why.
     * @return The repositories written, by name, in the order asked.
     * @throws java.io.IOException When files that must not reach the task could not be removed.
     */
    java.util.List<String> readAll(
            Project project,
            java.util.List<Repository> repositories,
            java.nio.file.Path into,
            SecretCheck secrets,
            RepositoryCount count,
            PrintWriter out,
            PrintWriter err)
            throws java.io.IOException {
        return readAll(project, repositories, into, secrets, count, out, err, false);
    }

    private java.util.List<String> readAll(
            final Project project,
            final java.util.List<Repository> repositories,
            final java.nio.file.Path into,
            final SecretCheck secrets,
            final RepositoryCount count,
            final PrintWriter out,
            final PrintWriter err,
            final boolean newestOnly)
            throws java.io.IOException {
        silent = false;
        failed = false;
        // Whatever an earlier start of this name left is no reading of today's mains; the name is
        // free by now, so nothing of it is in use.
        removePartial(into);
        try {
            org.fuin.porelo.wire.Directories.create(into);
            // The task's /workspace: its agent is another uid than the person, who made it under
            // the daemon's umask. Read-only all the same, by its mount.
            java.nio.file.Files.setPosixFilePermissions(
                    into, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (java.io.IOException ex) {
            err.println("porelo: could not make " + into + ": " + ex.getMessage());
            err.flush();
            return java.util.List.of();
        }
        final java.util.Map<String, Repository> each = new java.util.LinkedHashMap<>();
        repositories.forEach(repository -> each.putIfAbsent(repository.name(), repository));
        openVaultFor(each.values(), err);
        final java.util.concurrent.locks.ReentrantLock firstCopy =
                new java.util.concurrent.locks.ReentrantLock();
        final java.util.List<String> read = new java.util.ArrayList<>();
        try {
            RepositoryReads.run(
                    java.util.List.copyOf(each.keySet()),
                    name ->
                            // One question for a passphrase at most: asked above, by one thread.
                            org.fuin.porelo.app.account.VaultOpening.askingNobody(
                                    () ->
                                            readOne(
                                                    project,
                                                    java.util.Objects.requireNonNull(
                                                            each.get(name), "read by its name"),
                                                    into,
                                                    secrets,
                                                    firstCopy,
                                                    newestOnly)),
                    (name, one) -> {
                        out.print(one.out());
                        err.print(one.err());
                        out.flush();
                        err.flush();
                        if (one.stays() != null) {
                            throw one.stays();
                        }
                        final SecretCheck.Scan scan = one.scan();
                        if (scan == null) {
                            if (newestOnly && one.unanswered()) {
                                silent = true;
                            } else if (java.util.Objects.requireNonNull(
                                                    each.get(name), "read by its name")
                                            .upstream()
                                    != null) {
                                // One without an address has nothing to read, network or not.
                                failed = true;
                            }
                            return true;
                        }
                        read.add(name);
                        // Where the project refuses, the rest is not read and the start ends.
                        return secrets.judge(name, null, scan);
                    },
                    count);
        } finally {
            out.flush();
            err.flush();
        }
        return java.util.List.copyOf(read);
    }

    /** Whether the last {@link #readAll} left one out because its host did not answer. */
    private boolean silent;

    /** Whether the last {@link #readAll} left one with an address out for any other reason. */
    private boolean failed;

    /**
     * Returns whether the last {@link #readAll} of a whole project left every repository that has
     * an address out because its host did not answer: a start without a network goes on with
     * nothing to read.
     *
     * @return Whether it did.
     */
    boolean unanswered() {
        return silent && !failed;
    }

    /**
     * Opens a shut vault once, before several threads need it, where a repository's key is in it.
     */
    private void openVaultFor(
            final java.util.Collection<Repository> repositories, final PrintWriter err) {
        for (final Repository each : repositories) {
            final String address = each.upstream();
            if (address != null && lentFromVault(address)) {
                context.openIfShut(true, false, err);
                return;
            }
        }
    }

    private boolean lentFromVault(final String address) {
        try {
            final org.fuin.porelo.core.credential.Credential declared =
                    new org.fuin.porelo.app.account.NeedCredentials(context).git(address, null);
            return declared != null
                    && declared.source() == org.fuin.porelo.core.credential.Credential.Source.VAULT;
        } catch (RuntimeException ex) {
            // Said for the repository itself when it is read.
            return false;
        }
    }

    /**
     * What came of one repository.
     *
     * @param out What to say of it.
     * @param err What went wrong with it.
     * @param scan What its secret check found, or {@code null} when it is left out.
     * @param unanswered Whether it is left out because its host did not answer.
     * @param stays Why what a failed read wrote could not be removed, or {@code null}.
     */
    private record OneRead(
            String out,
            String err,
            SecretCheck.@Nullable Scan scan,
            boolean unanswered,
            java.io.@Nullable IOException stays) {}

    /** Writes one repository and scans it, or says why it is left out; prints nothing itself. */
    private OneRead readOne(
            final Project project,
            final Repository each,
            final java.nio.file.Path into,
            final SecretCheck secrets,
            final java.util.concurrent.locks.Lock firstCopy,
            final boolean newestOnly) {
        final java.io.StringWriter said = new java.io.StringWriter();
        final java.io.StringWriter wrong = new java.io.StringWriter();
        final PrintWriter out = new PrintWriter(said);
        final PrintWriter err = new PrintWriter(wrong);
        // A name is a directory here: one that is not a plain name would be a path elsewhere.
        if (!each.name().matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            err.println(
                    "porelo: repository '"
                            + each.name()
                            + "' is not read: its name is no directory name");
            return new OneRead("", wrong.toString(), null, false, null);
        }
        try {
            final org.fuin.porelo.gate.GitGate gate =
                    GateSupport.gate(context, project, each, null, seed(project, each, out));
            initialize(gate, firstCopy);
            if (newestOnly) {
                gate.refreshOrFail();
            } else {
                final String behind = gate.refresh();
                if (!behind.isEmpty()) {
                    err.println("porelo: " + each.name() + ": " + behind);
                }
            }
            final String commit = gate.readMain(into.resolve(each.name()));
            out.println(
                    "read      "
                            + each.name()
                            + " at "
                            + commit.substring(0, 12)
                            + " into "
                            + TaskRepositories.MOUNT
                            + "/"
                            + each.name());
            return new OneRead(
                    said.toString(),
                    wrong.toString(),
                    secrets.scan(gate.mirror(), commit),
                    false,
                    null);
        } catch (RuntimeException ex) {
            final boolean silent = org.fuin.porelo.app.model.UpstreamProbe.unanswered(ex);
            err.println(
                    "porelo: repository '"
                            + each.name()
                            + "' is not read, and the task starts without it: "
                            + (silent
                                    ? HostKeys.nameOf(String.valueOf(each.upstream()))
                                            + " did not answer: "
                                    : "")
                            + ex.getMessage());
            // Each repository's host for itself: the others may be at hosts this machine met.
            hostKeyHint(String.valueOf(ex.getMessage()), each, err);
            java.io.IOException stays = null;
            try {
                removePartial(into.resolve(each.name()));
            } catch (java.io.IOException left) {
                stays = left;
            }
            return new OneRead(said.toString(), wrong.toString(), null, silent, stays);
        }
    }

    /** Makes a first copy one at a time: it is large, and its git may take much memory. */
    private static void initialize(
            final org.fuin.porelo.gate.GitGate gate,
            final java.util.concurrent.locks.Lock firstCopy) {
        gate.initialize(
                copy -> {
                    try {
                        firstCopy.lockInterruptibly();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new org.fuin.porelo.core.process.CalledOff(ex);
                    }
                    try {
                        copy.run();
                    } finally {
                        firstCopy.unlock();
                    }
                });
    }

    /**
     * Takes away what an earlier or a failed read left.
     *
     * @throws java.io.IOException When something of it stays, which no task may be started on: it
     *     would read files nobody scanned.
     */
    private static void removePartial(final java.nio.file.Path partial) throws java.io.IOException {
        if (!java.nio.file.Files.exists(partial, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (java.util.stream.Stream<java.nio.file.Path> tree = java.nio.file.Files.walk(partial)) {
            for (final java.nio.file.Path path :
                    tree.sorted(java.util.Comparator.reverseOrder()).toList()) {
                java.nio.file.Files.deleteIfExists(path);
            }
        } catch (java.io.IOException | java.io.UncheckedIOException ex) {
            throw new java.io.IOException(
                    "the task cannot start, since "
                            + partial
                            + " holds files of an earlier or broken off read that could not be"
                            + " removed: "
                            + ex,
                    ex);
        }
    }

    /**
     * Returns the repository an empty mirror should be seeded from.
     *
     * <p>Only reached when neither {@code --upstream} nor the project names one. Standing in a
     * checkout is taken as meaning that checkout, so the common case needs no flag. It is printed
     * rather than assumed silently, and only committed history is copied - a bare clone has no
     * working tree.
     *
     * <p><strong>Only for the project's own repository.</strong> The checkout somebody is standing
     * in is the project's own - that is where {@code project.yml} is - so seeding a repository the
     * project merely names from it would fill that repository's mirror with somebody else's
     * history. A named repository with no upstream simply starts empty, which is what it is.
     *
     * @param project The project.
     * @param chosen The repository this task works on.
     * @param out Where to report.
     * @return Path of the work tree, or {@code null} when there is none.
     */
    @org.jspecify.annotations.Nullable
    private String seed(Project project, Repository chosen, PrintWriter out) {
        if (!chosen.name().equals(project.name())) {
            return null;
        }
        if (upstream != null
                || chosen.hasUpstream()
                || java.nio.file.Files.isDirectory(
                        GateSupport.mirror(context, project, chosen).resolve("objects"))) {
            // A mirror that exists is never re-seeded, so saying it would be seeded is a lie.
            return null;
        }
        // The organization's project's own repository is seeded from the clone its start judged.
        // That clone IS its history, and nothing should fetch it twice from the forge.
        final java.nio.file.Path clone =
                context.paths().projects().organizationClone(project.name());
        if (java.nio.file.Files.isDirectory(clone.resolve(".git"))) {
            out.println("seed      " + clone + " (the judged clone)");
            return clone.toString();
        }
        // A project of this machine alone: the checkout beside its file, wherever a person stands.
        final java.nio.file.Path file = ProjectSource.resolve(context, project.name()).file();
        final java.nio.file.Path local =
                file == null
                        ? null
                        : ownCheckout(
                                context.projectReader(),
                                project.name(),
                                file.toAbsolutePath().normalize().resolveSibling("."));
        if (local == null) {
            return null;
        }
        out.println("seed      " + local + " (committed history only)");
        return local.toString();
    }

    /**
     * Returns the checkout a command runs in when it is the project's own repository, the one its
     * project file is in.
     *
     * <p>Any checkout it ran in was taken: through the daemon that is its home, and a home kept in
     * git gave the agent's mirror its whole history.
     *
     * @param projectReader The reader, including the caller's placement.
     * @param project The project's name.
     * @param here Where the command runs.
     * @return The checkout's top level, or {@code null} when it is not the project's own.
     */
    static java.nio.file.@org.jspecify.annotations.Nullable Path ownCheckout(
            final ProjectReader projectReader, String project, java.nio.file.Path here) {
        final java.nio.file.Path local =
                org.fuin.porelo.core.process.LocalRepository.topLevel(
                        new org.fuin.porelo.core.process.BoundedCommandRunner(), here);
        if (local == null) {
            return null;
        }
        try {
            return projectReader.read(local.resolve("project.yml")).name().equals(project)
                    ? local
                    : null;
        } catch (final RuntimeException ex) {
            return null;
        }
    }

    /**
     * Clones the mirror into the container's workspace.
     *
     * @param runner Runs it inside the container.
     * @param workspace What to clone and where from.
     * @param container Container name.
     * @param environment What the clone needs - the gate's URL and its token.
     * @param out Where progress is reported.
     * @param err Where a failure is reported.
     */
    boolean prepareWorkspace(
            TaskRunner runner,
            TaskWorkspace workspace,
            String container,
            java.util.Map<String, String> environment,
            PrintWriter out,
            PrintWriter err) {

        final java.nio.file.Path log =
                context.paths().tasks().containerState(container).resolve("workspace.log");
        final org.fuin.porelo.runtime.container.CommandOutcome outcome =
                runner.execute(
                        container,
                        environment,
                        workspace.cloneCommand(context.limits()),
                        log,
                        context.limits().services(java.time.Duration.ofMinutes(5)));
        String problem = null;
        String said = "";
        try {
            said =
                    java.nio.file.Files.isRegularFile(log)
                            ? java.nio.file.Files.readString(log)
                            : "";
            problem =
                    TaskWorkspace.fetchProblem(said, TaskWorkspace.fetchSeconds(context.limits()));
        } catch (java.io.IOException ex) {
            // Unread, nothing is said about the fetch; the outcome below still is.
        }
        startedFrom = outcome.done() ? TaskWorkspace.startedFrom(said) : null;
        if (problem != null) {
            err.println("porelo: the workspace starts without its remote: " + problem);
            err.flush();
        }
        if (outcome.done()) {
            out.println("workspace " + TaskWorkspace.MOUNT + " ready");
        } else {
            err.println(
                    CredentialWiring.commandLogEnd(
                            context,
                            "porelo: could not prepare the workspace" + unended(outcome),
                            log,
                            environment));
            err.flush();
        }
        out.flush();
        return outcome.done();
    }

    /**
     * What a failure's line adds where a command did not end: its task is gone, or nobody knows.
     */
    static String unended(final org.fuin.porelo.runtime.container.CommandOutcome outcome) {
        final String why = outcome.notEnded();
        return why == null ? "" : ": " + why;
    }

    private @Nullable String startedFrom;

    /**
     * Returns the commit the last {@link #prepareWorkspace} made a new workspace from.
     *
     * @return The full commit, or {@code null} when it checked none out.
     */
    @Nullable String startedFrom() {
        return startedFrom;
    }

    /** The name a new task of that name gets, or "" when it is too long to get one. */
    private String newName(org.fuin.porelo.core.project.Project project, String task) {
        try {
            return TaskRunner.of(context).containerName(project, task);
        } catch (IllegalArgumentException tooLong) {
            return "";
        }
    }
}
