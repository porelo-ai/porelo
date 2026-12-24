package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.model.BuildsNeed;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.jspecify.annotations.Nullable;

/**
 * Starts the helper that tells a task what the build of its push did, when its project or host
 * names a forge under {@code builds}.
 */
public final class BuildsWiring {

    /** The helper's name: its pid file, its log and its entry in the resume record. */
    static final String HELPER = TaskBuilds.HELPER;

    private final PoreloContext context;

    private final CredentialWiring.Recorder recorder;

    /** Starts the helper and keeps its handle, so a start that fails after it ends it. */
    private final HelperStarts.Starter starter;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param recorder Where a started helper is written down, so a resumed task starts it again.
     */
    public BuildsWiring(final PoreloContext context, final CredentialWiring.Recorder recorder) {
        this(context, recorder, ProcessBuilder::start);
    }

    /** As the other constructor, with what starts the helper. */
    BuildsWiring(
            final PoreloContext context,
            final CredentialWiring.Recorder recorder,
            final HelperStarts.Starter starter) {
        this.starter = starter;
        this.context = context;
        this.recorder = recorder;
    }

    /**
     * Returns the helper's command line: nothing secret, and nothing a resumed run has to change.
     *
     * @param context The machine.
     * @param container The task.
     * @param branch The branch it pushes to.
     * @param upstream The repository it pushes to.
     * @param builds What the project or host names.
     * @return Command and arguments.
     */
    static List<String> command(
            final PoreloContext context,
            final String container,
            final String branch,
            final String upstream,
            final Builds builds) {
        final Path state = context.paths().tasks().containerState(container);
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                PoreloBinary.path(),
                                "task",
                                "watch-builds",
                                container,
                                "--branch",
                                branch,
                                "--upstream",
                                upstream,
                                "--forge",
                                builds.adapter(),
                                "--address",
                                builds.address(),
                                "--logs",
                                builds.logs(),
                                "--pid-file",
                                state.resolve(HELPER + ".pid").toString()));
        if (!builds.api().isEmpty()) {
            command.add("--api");
            command.add(builds.api());
        }
        if (builds.credential() != null) {
            command.add("--credential");
            command.add(builds.credential());
        }
        return List.copyOf(command);
    }

    /**
     * Starts the helper, once the container runs: it hands files into it.
     *
     * @param project The project.
     * @param repository The repository the task works on.
     * @param container The task.
     * @param branch The task's branch at the upstream, as its start settled it, the one the forge
     *     builds; {@code null} for a task without a gate.
     * @param hostBuilds What this task's host names, or {@code null} off a host or without builds.
     * @param out Where progress goes.
     * @param err Where a reason it was not started goes.
     * @return Whether the helper started: without it no build of the task is reported, though its
     *     project follows them.
     */
    public boolean start(
            final Project project,
            final Repository repository,
            final String container,
            final @Nullable String branch,
            final @Nullable Builds hostBuilds,
            final PrintWriter out,
            final PrintWriter err) {
        final Builds own = project.builds();
        final Builds selected = own == null ? hostBuilds : own;
        // A checkout Porelo made is no repository a forge builds: its sources are.
        if (selected == null || repository.made() || !follows(project, hostBuilds)) {
            return false;
        }
        // A guarded task gains only the failed logs it needs to repair its work.
        final Builds builds =
                project.securityClass() == SecurityClass.GUARDED
                        ? new Builds(
                                selected.adapter(),
                                selected.address(),
                                selected.api(),
                                Builds.FAILURE,
                                selected.credential())
                        : selected;
        final String upstream =
                repository.upstream() != null ? repository.upstream() : project.upstream();
        if (upstream == null || branch == null) {
            err.println(
                    "porelo: the task has no upstream branch, so it is not told what its builds did");
            err.flush();
            return false;
        }
        final List<String> command;
        try {
            command = new ArrayList<>(command(context, container, branch, upstream, builds));
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            // Fail closed: nothing reads these builds, and a person is told which fix is theirs.
            err.println(
                    "porelo: " + ex.getMessage() + ". This task is not told what its builds did.");
            err.flush();
            said(container, selected.adapter(), String.valueOf(ex.getMessage()));
            return false;
        }
        if (project.securityClass() == SecurityClass.GUARDED) {
            command.add("--builds-only");
        }
        if (own == null) {
            // A start with the vault shut cannot see the value is missing: the helper, once the
            // vault opens without it, names the host's command and not a declaration.
            command.add("--from-host");
        }
        // Said only where a token would help: a task without a branch is told no builds anyway.
        final MissingCredential missing;
        try {
            missing = own == null ? missing(context, selected, upstream, "restart") : null;
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            // The host's forge settings do not read, or two credentials answer: the task runs
            // without its builds and a person is told which fix is theirs.
            err.println(
                    "porelo: " + ex.getMessage() + ". This task is not told what its builds did.");
            err.flush();
            said(container, selected.adapter(), String.valueOf(ex.getMessage()));
            return false;
        }
        if (missing != null) {
            final String problem = problem(project, missing);
            err.println("porelo: " + problem);
            err.flush();
            said(container, selected.adapter(), problem, missing, command);
            return false;
        }
        try {
            InstalledBuildReader.find(builds.adapter(), context.paths().adapterRoots());
        } catch (RuntimeException ex) {
            // The task runs either way: the builds are what it is told, not what it needs to work.
            err.println(
                    "porelo: " + ex.getMessage() + " This task is not told what its builds did.");
            err.flush();
            said(container, builds.adapter(), String.valueOf(ex.getMessage()));
            return false;
        }
        // The run it follows, read now the container runs: one the helper read itself could be
        // a later run under the same name.
        final java.util.Optional<org.fuin.porelo.runtime.container.RunMark> mark;
        try {
            mark = context.containers().markOf(container);
        } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            final String problem =
                    "the helper that follows them was not started, since "
                            + TaskControl.UNASKED
                            + ": "
                            + ex.getMessage();
            err.println("porelo: " + problem + "; the task is not told what its builds did");
            err.flush();
            said(container, selected.adapter(), problem);
            return false;
        }
        if (mark.isEmpty()) {
            final String problem =
                    "the helper that follows them was not started, since the task does not run";
            err.println("porelo: " + problem + "; the task is not told what its builds did");
            err.flush();
            said(container, selected.adapter(), problem);
            return false;
        }
        command.add("--run=" + mark.get().value());
        final Path state = context.paths().tasks().containerState(container);
        try {
            starter.start(
                    HelperStarts.traced(
                            HELPER,
                            new ProcessBuilder(
                                            org.fuin.porelo.core.process.Scope.helper(
                                                    "porelo " + container + " " + HELPER, command))
                                    .redirectErrorStream(true)
                                    .redirectOutput(RunLog.into(state.resolve(HELPER + ".log")))));
            recorder.record(HELPER, command, Map.of(), TaskHelpers.AFTER);
            said(container, builds.adapter(), "");
            out.println(
                    "builds         "
                            + builds.adapter()
                            + " at "
                            + builds.address()
                            + ", read with the person's credential; each verdict arrives in"
                            + " /porelo/files");
            if (project.securityClass() == SecurityClass.ONLINE) {
                // Said at the start, since the person who approves it must not be its author.
                out.println(
                        "pull request   opened from "
                                + branch
                                + " at the task's first push, "
                                + (own == null
                                        ? "as the task's own forge account, never the person's"
                                        : "as the forge account of the person's credential at "
                                                + builds.address()));
            }
            out.flush();
            return true;
        } catch (java.io.IOException ex) {
            err.println(
                    "porelo: the builds helper did not start ("
                            + ex.getMessage()
                            + "); the task is not told"
                            + " what its builds did");
            said(
                    container,
                    builds.adapter(),
                    "the helper that follows them did not start: " + ex.getMessage());
        }
        out.flush();
        err.flush();
        return false;
    }

    /**
     * Returns whether the task's builds are followed at all: a forge named by the project or its
     * host, for a project whose class lets its work reach that forge.
     *
     * @param project The project.
     * @param hostBuilds What this task's host names, or {@code null} off a host or without builds.
     * @return Whether a build watch is started for its tasks.
     */
    public static boolean follows(final Project project, final @Nullable Builds hostBuilds) {
        final Builds own = project.builds();
        final Builds selected = own == null ? hostBuilds : own;
        return selected != null
                && project.securityClass() != SecurityClass.OFFLINE
                && (own == null || project.securityClass() == SecurityClass.ONLINE);
    }

    /** Only a host's current file adds builds when the project names none. */
    static @Nullable Builds hostBuilds(
            final Project project, final boolean onHost, final OrganizationProjects projects)
            throws java.io.IOException {
        if (!onHost
                || project.builds() != null
                || project.securityClass() == SecurityClass.OFFLINE) {
            return null;
        }
        final OrganizationProjects.Placed hosted = projects.host(project.name());
        return hosted == null ? null : hosted.builds();
    }

    /** A shut vault cannot establish that a value is missing. */
    static @Nullable MissingCredential missing(
            final PoreloContext context,
            final Builds builds,
            final String upstream,
            final String afterStore) {
        return missing(context, builds, upstream, afterStore, HostCentral.ATTRIBUTES);
    }

    /** As above, with the host's forge settings read through the given ownership check. */
    static @Nullable MissingCredential missing(
            final PoreloContext context,
            final Builds builds,
            final @Nullable String upstream,
            final String afterStore,
            final org.fuin.porelo.wire.RootOwnedFile.Attributes attributes) {
        return BuildsNeed.missing(context, builds, upstream, afterStore, attributes);
    }

    /** The sentence and the structured remedy take their command from the same value. */
    static String problem(final Project project, final MissingCredential missing) {
        return "the builds of "
                + project.name()
                + " cannot be read: "
                + missing.words()
                + "; run "
                + String.join(" ", missing.storeCommand())
                + " on this host, then start the task again to be told its builds";
    }

    /**
     * Writes down for the task's view which reader follows its builds; a failure here only costs
     * that view.
     */
    private void said(final String container, final String forge, final String problem) {
        said(container, forge, problem, null, List.of());
    }

    private void said(
            final String container,
            final String forge,
            final String problem,
            final @Nullable MissingCredential credential,
            final List<String> deferred) {
        try {
            new TaskBuilds(context.paths().tasks())
                    .reader(container, forge, problem, credential, deferred);
        } catch (java.io.IOException ex) {
            // The helper still works; a person sees nothing about builds until it writes the view
            // itself.
        }
    }
}
