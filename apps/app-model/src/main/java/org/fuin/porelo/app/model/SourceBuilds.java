package org.fuin.porelo.app.model;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.core.process.HelperScope;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.SubtreeRelease;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;

/**
 * Follows the builds of the repositories a task's work is released to: which are followed, what
 * reads each, and the helper that does.
 *
 * <p>A source's helper starts from its release, since nothing of the task is at the source before,
 * and is one process for one source: what one reader answers never waits for another's.
 */
public final class SourceBuilds {

    /** Held while a source's helper is started, by whichever process released to it. */
    private static final String LOCK = "builds-start.lock";

    /** How the address of a repository reached over ssh begins. */
    private static final String SSH = "ssh://";

    /** What a gate's own variables start with. */
    private static final String GATE_VARIABLES = "PORELO_GATE_";

    private SourceBuilds() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Tells whether the builds of a project's sources are followed: in an online project alone,
     * where a task pushes again as soon as it reads a verdict. The checkout's own repository has a
     * rule of its own.
     *
     * @param securityClass The project's class, or {@code null} when it is not known.
     * @return Whether they are.
     */
    public static boolean follows(final @Nullable SecurityClass securityClass) {
        return securityClass == SecurityClass.ONLINE;
    }

    /**
     * Returns the name of a source's helper: of its pid file, its log and its scope. Never the
     * directory, which can hold what no file name may.
     *
     * @param sources The task's sources.
     * @param source One of them.
     * @return The name.
     */
    public static String helper(final TaskSources sources, final TaskSources.Source source) {
        return TaskBuilds.HELPER
                + "-"
                + sources.all().indexOf(source)
                + "-"
                + hash(source.directory());
    }

    private static String hash(final String directory) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(directory.getBytes(StandardCharsets.UTF_8)),
                            0,
                            6);
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * Follows the builds of a source something was just pushed to, when its project does, and does
     * nothing while its helper runs.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param task The task's name in it.
     * @param source The source.
     */
    public static void follow(
            final PoreloContext context,
            final String project,
            final String task,
            final TaskSources.Source source) {
        final TaskIdentity identity = TaskHistory.find(context, project, task);
        if (identity == null) {
            return;
        }
        final Project known =
                WorkTarget.classedOf(
                        context, GateSupport.byName(context, project), identity.container());
        if (!follows(known.securityClass())) {
            return;
        }
        final TaskSources sources = TaskSources.recorded(context, identity.container());
        // Work released after its task is gone, or after another task took the name, has no task to
        // tell. The helper follows the run asked about here, and ends with it.
        if (!sources.all().contains(source)) {
            return;
        }
        final RunMark mark;
        try {
            mark = context.containers().markOf(identity.container()).orElse(null);
        } catch (final RuntimeUnreachable ex) {
            // Nothing says it runs: its next push or start follows them.
            return;
        }
        if (mark != null) {
            start(context, known, identity.container(), sources, source, mark);
        }
    }

    /**
     * Follows the builds of each source that holds a commit of a task and whose helper does not
     * run. One that cannot be followed says why where its builds are listed and stops nothing.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param repository The repository the task works on, or {@code null} for the project's own.
     * @param task The task's name in the project.
     * @param container The task's container, which runs.
     */
    public static void resumed(
            final PoreloContext context,
            final String project,
            final @Nullable String repository,
            final String task,
            final String container) {
        final TaskSources sources = TaskSources.recorded(context, container);
        if (sources.all().isEmpty()) {
            return;
        }
        final Project known =
                WorkTarget.classedOf(context, GateSupport.byName(context, project), container);
        if (!follows(known.securityClass())) {
            return;
        }
        final Map<String, SourceReleases.Push> pushes =
                SourceReleases.kept(
                        GateSupport.mirror(context, project, repository), task, sources);
        // Read once, right after the run began: a helper started without it would follow
        // whatever run the name has when it looks, another one too.
        final RunMark mark;
        try {
            mark = context.containers().markOf(container).orElse(null);
        } catch (final RuntimeUnreachable ex) {
            return;
        }
        if (mark == null) {
            return;
        }
        for (final TaskSources.Source source : sources.all()) {
            final SourceReleases.Push push = pushes.get(source.directory());
            if (push != null && push.held()) {
                start(context, known, container, sources, source, mark);
            }
        }
    }

    private static void start(
            final PoreloContext context,
            final Project project,
            final String container,
            final TaskSources sources,
            final TaskSources.Source source,
            final RunMark mark) {
        final Path state = context.paths().tasks().containerState(container);
        final String name = helper(sources, source);
        final Path pid = state.resolve(name + ".pid");
        if (!Files.isDirectory(state) || HelperPid.verified(pid).isPresent()) {
            return;
        }
        final TaskBuilds builds = new TaskBuilds(context.paths().tasks());
        try {
            final Builds read;
            try {
                read = reading(context, project, source);
            } catch (final ProjectException ex) {
                builds.source(
                        container,
                        source.directory(),
                        unread("", String.valueOf(ex.getMessage()), null));
                return;
            }
            final MissingCredential missing;
            try {
                InstalledBuildReader.find(read.adapter(), context.paths().adapterRoots());
                missing =
                        BuildsNeed.missing(
                                context, read, source.address(), "restart", HostCentral.ATTRIBUTES);
            } catch (final RuntimeException ex) {
                builds.source(
                        container,
                        source.directory(),
                        unread(read.adapter(), String.valueOf(ex.getMessage()), null));
                return;
            }
            if (missing != null) {
                builds.source(
                        container,
                        source.directory(),
                        unread(read.adapter(), problem(missing), missing));
                return;
            }
            final List<String> command = command(context, container, name, source, read, mark);
            FileLocks.holdingInside(
                    state.resolve(LOCK),
                    () -> {
                        if (HelperPid.verified(pid).isEmpty()) {
                            launched(
                                    builds,
                                    container,
                                    source.directory(),
                                    read.adapter(),
                                    () -> started(context, container, name, command));
                        }
                        return name;
                    });
        } catch (final IOException ex) {
            said(
                    builds,
                    container,
                    source,
                    "the helper that follows them did not start: " + ex.getMessage());
        }
    }

    /** Starts a helper, which may be what says next why it cannot read the builds. */
    @FunctionalInterface
    interface Launch {

        /** Starts it. */
        void run() throws IOException;
    }

    /** Takes back what an earlier helper said, then starts the next, whose word stays. */
    static void launched(
            final TaskBuilds builds,
            final String container,
            final String directory,
            final String reader,
            final Launch launch)
            throws IOException {
        builds.source(
                container,
                directory,
                new TaskBuilds.SourceView(reader, "", false, List.of(), null));
        launch.run();
    }

    /**
     * Starts it and records its process. It is not named in the task's resume record, whose helpers
     * a resume waits for and fails without: {@link #resumed} brings it back.
     */
    private static void started(
            final PoreloContext context,
            final String container,
            final String name,
            final List<String> command)
            throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        final Path log = state.resolve(name + ".log");
        // Begun anew, as each helper's log is.
        Files.deleteIfExists(log);
        final ProcessBuilder builder =
                new ProcessBuilder(HelperScope.command(container, name, command))
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        withoutTheGates(builder.environment());
        HelperEnvironment.trace(builder.environment(), ServedTask.BUILDS);
        final Process process = builder.start();
        // Here and not only by the helper: the next release, and what ends the task, find it before
        // it has come up.
        HelperPid.record(state.resolve(name + ".pid"), process.toHandle());
    }

    /** A task's gate starts the helper, and its token and upstream are the gate's alone. */
    static void withoutTheGates(final Map<String, String> environment) {
        environment.keySet().removeIf(each -> each.startsWith(GATE_VARIABLES));
    }

    private static TaskBuilds.SourceView unread(
            final String reader, final String problem, final @Nullable MissingCredential missing) {
        return new TaskBuilds.SourceView(reader, problem, true, List.of(), missing);
    }

    private static void said(
            final TaskBuilds builds,
            final String container,
            final TaskSources.Source source,
            final String problem) {
        try {
            builds.source(
                    container,
                    source.directory(),
                    new TaskBuilds.SourceView("", problem, false, List.of(), null));
        } catch (final IOException ex) {
            // The task's state is gone, and whoever would read it with it.
        }
    }

    private static String problem(final MissingCredential missing) {
        return "its builds cannot be read: "
                + missing.words()
                + "; run "
                + String.join(" ", missing.storeCommand())
                + " on this host, then the task's next push or start follows them";
    }

    /**
     * Returns what reads a source's builds: the project's, or its host's, where they read the
     * source's address, else the build source a person keeps for it. A failed job's log alone is
     * read, whatever either names.
     *
     * @param context The machine.
     * @param project The project.
     * @param source The source.
     * @return It.
     * @throws ProjectException When nothing reads them, or what is kept reads another host.
     */
    static Builds reading(
            final PoreloContext context, final Project project, final TaskSources.Source source) {
        Builds named = project.builds();
        if (named == null) {
            try {
                final OrganizationProjects.Placed hosted =
                        OrganizationProjects.of(context).host(project.name());
                named = hosted == null ? null : hosted.builds();
            } catch (final IOException ex) {
                throw new ProjectException("what this host says of the project does not read");
            }
        }
        if (named != null && serves(named.address(), source.address())) {
            return new Builds(
                    named.adapter(),
                    named.address(),
                    named.api(),
                    Builds.FAILURE,
                    named.credential());
        }
        final SubtreeSources.Build kept = source.build();
        if (kept == null) {
            throw new ProjectException(
                    "nothing reads its builds: the project's builds are not read at its address,"
                            + " and no build source is kept for it");
        }
        // The credential of one host is never lent for a repository of another.
        if (!serves(kept.address(), source.address())) {
            throw new ProjectException(
                    "the build source kept for it is at another host than its address");
        }
        return new Builds(
                kept.adapter(),
                kept.address(),
                kept.api() == null ? "" : kept.api(),
                Builds.FAILURE,
                kept.credential());
    }

    /**
     * Tells whether an instance is the one a repository is at: the same host, and the same port
     * where both are reached over the web. A repository reached over ssh names the host alone.
     *
     * @param instance The instance's address.
     * @param repository The repository's address.
     * @return Whether it is.
     */
    static boolean serves(final String instance, final String repository) {
        final URI at = uri(instance);
        final URI of = uri(repository);
        if (at == null
                || of == null
                || at.getHost() == null
                || !at.getHost().equalsIgnoreCase(of.getHost())) {
            return false;
        }
        return SSH.equalsIgnoreCase(of.getScheme() + "://")
                || String.valueOf(at.getScheme()).equalsIgnoreCase(of.getScheme())
                        && port(at) == port(of);
    }

    /**
     * Returns where in an instance a repository lies, as a credential's part is compared with it.
     *
     * @param instance The instance's address.
     * @param repository The repository's address.
     * @return Its path without a leading slash or a git suffix; {@code null} for a repository that
     *     is not at the instance, or an address whose path names none.
     */
    static @Nullable String path(final String instance, final String repository) {
        if (!serves(instance, repository)) {
            return null;
        }
        final URI address = URI.create(slashed(repository));
        final String path =
                address.getRawPath()
                        // One alone, as git's need is asked: a doubled one names no part.
                        .replaceFirst("^/", "")
                        .replaceFirst("/+$", "")
                        .replaceFirst("\\.git$", "");
        // A path that climbs, encoded or not, would name a part it does not lie in.
        return path.isEmpty() || List.of(address.getPath().split("/")).contains("..") ? null : path;
    }

    private static int port(final URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return "https".equals(String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT)) ? 443 : 80;
    }

    /** An address as a URI's text; a path on the machine stays as it is. */
    private static String slashed(final String address) {
        if (address.contains("://")) {
            return address;
        }
        // user@host:path, as git writes an ssh address; a path has its '/' first.
        final int colon = address.indexOf(':');
        if (colon < 1 || address.indexOf('/') >= 0 && address.indexOf('/') < colon) {
            return address;
        }
        return SSH
                + address.substring(0, colon)
                + "/"
                + address.substring(colon + 1).replaceFirst("^/+", "");
    }

    private static @Nullable URI uri(final String address) {
        try {
            return URI.create(slashed(address));
        } catch (final IllegalArgumentException ex) {
            return null;
        }
    }

    private static List<String> command(
            final PoreloContext context,
            final String container,
            final String name,
            final TaskSources.Source source,
            final Builds builds,
            final RunMark mark) {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                PoreloBinary.path(),
                                "task",
                                "watch-builds",
                                container,
                                // One word each, so that a directory is never taken for an option.
                                "--source=" + source.directory(),
                                "--builds-only",
                                "--branch",
                                source.branch(),
                                "--upstream",
                                source.address(),
                                "--forge",
                                builds.adapter(),
                                "--address",
                                builds.address(),
                                "--logs",
                                builds.logs(),
                                "--pid-file",
                                context.paths()
                                        .tasks()
                                        .containerState(container)
                                        .resolve(name + ".pid")
                                        .toString()));
        if (!builds.api().isEmpty()) {
            command.add("--api");
            command.add(builds.api());
        }
        if (builds.credential() != null) {
            command.add("--credential");
            command.add(builds.credential());
        }
        // The run it follows: a task stopped and started again under the name is another.
        command.add("--run=" + mark.value());
        return List.copyOf(command);
    }

    /**
     * Returns whether a task's work counts as built, over the sources it was pushed to and the
     * checkout's own repository: {@code success} once each one's newest commit built, {@code
     * failure} when one of them failed or was cancelled, else {@code pending}.
     *
     * <p>A source whose builds nothing can read until a person acts is left out, as is one nothing
     * changed in; each says so in its own entry. One the newest work did not reach is pending.
     *
     * @param pushes What each source got, by directory.
     * @param views What is known of the builds of each of the task's sources, by directory.
     * @param own The verdict of the checkout's own newest commit, "" while it has none, or {@code
     *     null} when its builds are not followed.
     * @return It, or {@code null} before the first release and where no build is followed.
     */
    static @Nullable String built(
            final Map<String, SourceReleases.Push> pushes,
            final Map<String, TaskBuilds.SourceView> views,
            final @Nullable String own) {
        if (pushes.isEmpty()) {
            return null;
        }
        final List<String> verdicts = new ArrayList<>();
        for (final Map.Entry<String, TaskBuilds.SourceView> each : views.entrySet()) {
            final SourceReleases.Push push = pushes.get(each.getKey());
            if (each.getValue().unread()
                    || push != null && push.state() == SubtreeRelease.State.UNCHANGED) {
                continue;
            }
            // In any other state the newest work is not known to be there, so no earlier verdict
            // stands for it.
            verdicts.add(
                    push != null && push.state() == SubtreeRelease.State.PUSHED
                            ? verdict(each.getValue().builds(), push.commit())
                            : "");
        }
        if (own != null) {
            verdicts.add(own);
        }
        if (verdicts.isEmpty()) {
            return null;
        }
        if (verdicts.stream().anyMatch(List.of("failure", "cancelled")::contains)) {
            return "failure";
        }
        return verdicts.stream().allMatch("success"::equals) ? "success" : "pending";
    }

    /**
     * Returns the newest verdict of one commit.
     *
     * @param builds A branch's builds.
     * @param commit The commit.
     * @return It, or "" before there is one.
     */
    static String verdict(final List<TaskBuilds.Seen> builds, final String commit) {
        return builds.stream()
                .filter(seen -> seen.commit().equals(commit))
                .map(TaskBuilds.Seen::verdict)
                .findFirst()
                .orElse("");
    }
}
