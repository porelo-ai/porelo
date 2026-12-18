package org.fuin.porelo.app.gate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.wire.varlink.Caller;
import org.jspecify.annotations.Nullable;

/**
 * The two ways a task's work reaches its source repositories: an approval, and a gate's pass-on.
 */
final class SourceApproval {

    private SourceApproval() {}

    /**
     * Releases approved work to its task's sources.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param gate The gate that holds the work.
     * @param name The push.
     * @param branch Where the checkout's own work goes next.
     * @param commit The commit the person reviewed.
     * @param by Who approved it.
     * @return What each source got; none for a task without sources.
     */
    static List<SourceReleases.Push> release(
            final PoreloContext context,
            final String project,
            final GitGate gate,
            final String name,
            final String branch,
            final String commit,
            final Caller by) {
        final Path mirror = gate.mirror();
        // Work that names no task of its own, as an agent's rescue, was started with no sources.
        if (!name.matches(Project.TASK_NAME_PATTERN)
                || TaskSources.waiting(mirror, name).all().isEmpty()) {
            return List.of();
        }
        gate.refuseUnforwardable(name, branch, commit);
        return released(context, project, mirror, name, commit, by);
    }

    /**
     * Releases work an online task's gate passed on while a source did not get it.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param gate The gate that passed it on.
     * @param name The push.
     * @param commit The commit named.
     * @param by Who asked for it.
     * @return What each source got, or {@code null} when nothing of this commit is open.
     */
    static @Nullable List<SourceReleases.Push> left(
            final PoreloContext context,
            final String project,
            final GitGate gate,
            final String name,
            final String commit,
            final Caller by) {
        final Path mirror = gate.mirror();
        if (gate.mode() != GateMode.ONLINE
                || commit.isEmpty()
                || !name.matches(Project.TASK_NAME_PATTERN)
                || !SourceReleases.open(mirror, name, TaskSources.waiting(mirror, name))
                        .equals(commit)) {
            return null;
        }
        final List<SourceReleases.Push> pushes =
                releases(context, project, mirror).releaseOpen(mirror, name, commit);
        if (pushes != null) {
            record(context, project, name, pushes, by);
        }
        return pushes;
    }

    private static List<SourceReleases.Push> released(
            final PoreloContext context,
            final String project,
            final Path mirror,
            final String name,
            final String commit,
            final Caller by) {
        final List<SourceReleases.Push> pushes =
                releases(context, project, mirror).release(mirror, name, commit);
        record(context, project, name, pushes, by);
        return pushes;
    }

    private static SourceReleases releases(
            final PoreloContext context, final String project, final Path mirror) {
        final Project known = GateSupport.byName(context, project);
        return SourceReleases.of(
                context,
                project,
                repositoryOf(context, known, mirror),
                mirror,
                known.limits().passOn());
    }

    private static void record(
            final PoreloContext context,
            final String project,
            final String name,
            final List<SourceReleases.Push> pushes,
            final Caller by) {
        pushes.forEach(
                push ->
                        EventLog.record(
                                context, EventLog.SOURCE_RELEASED, project, name, said(push), by));
    }

    /** The repository a mirror is of, whose own credentials its sources may name. */
    private static String repositoryOf(
            final PoreloContext context, final Project project, final Path mirror) {
        return project.allRepositories().stream()
                .filter(each -> GateSupport.mirror(context, project, each).equals(mirror))
                .map(Repository::name)
                .findFirst()
                .orElse(project.name());
    }

    /**
     * Returns a task's pass-on that goes on to its sources.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository's name.
     * @param mirror Its mirror.
     * @param task The task.
     * @param limit How long one push may take.
     * @param upstream The pass-on to the checkout's own upstream.
     * @param went Whether the gate's own record says that a commit went there.
     * @return The pass-on, which the caller closes.
     */
    static SourcePassing passing(
            final PoreloContext context,
            final Project project,
            final String repository,
            final Path mirror,
            final String task,
            final Duration limit,
            final GitHttpServer.Upstream upstream,
            final java.util.function.Predicate<String> went) {
        final SourceReleases releases =
                SourceReleases.of(context, project.name(), repository, mirror, limit);
        return new SourcePassing(
                upstream,
                commit -> SourceReleases.prepare(mirror, task, commit),
                commit -> SourceReleases.want(mirror, task, commit),
                () -> {
                    SourceReleases.settle(mirror, task, went);
                    return releases.releaseWanted(mirror, task);
                },
                pushes ->
                        pushes.forEach(
                                push ->
                                        EventLog.record(
                                                context,
                                                EventLog.SOURCE_RELEASED,
                                                project.name(),
                                                task,
                                                said(push))));
    }

    /** What the event log says of one source: never its address. */
    private static String said(final SourceReleases.Push push) {
        return push.directory()
                + ": "
                + push.state().name().toLowerCase(Locale.ROOT)
                + (push.commit().isEmpty() ? "" : " onto " + push.branch() + " at " + push.commit())
                + (push.detail().isEmpty() ? "" : ", " + push.detail());
    }

    /**
     * Returns one source's line for a terminal.
     *
     * @param push What it got.
     * @return The line.
     */
    static String line(final SourceReleases.Push push) {
        return TerminalText.line(
                "source    "
                        + push.directory()
                        + " "
                        + push.state().name().toLowerCase(Locale.ROOT)
                        + (push.complete() && !push.commit().isEmpty()
                                ? " to " + push.branch() + " at " + push.address()
                                : "")
                        + (push.detail().isEmpty() ? "" : ": " + push.detail()));
    }
}
