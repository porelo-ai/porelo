package org.fuin.porelo.app.gate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.SourceBuilds;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.GitHttpServer;
import org.jspecify.annotations.Nullable;

/**
 * The two ways a task's work reaches its source repositories: an approval, and a gate's pass-on.
 */
final class SourceApproval {

    /** Why work in a made checkout that no source is kept for goes nowhere. */
    static final String NO_SOURCES =
            "this checkout is one Porelo made and gets nothing back, and no source is kept for this"
                    + " task, so its work has nowhere to go: reject it";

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
        final boolean made = alone(context, project, gate, name);
        if (!made && target(context, project, gate, name) == WorkTarget.Kind.CHECKOUT) {
            // Its subtrees' own repositories are the person's to push to.
            return List.of();
        }
        if (!sourced(gate, name)) {
            if (made) {
                throw new GateException(NO_SOURCES);
            }
            return List.of();
        }
        if (made) {
            gate.bindReviewed(name, commit);
        } else {
            gate.refuseUnforwardable(name, branch, commit);
        }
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
                known.limits().passOn(),
                (task, source) -> SourceBuilds.follow(context, project, task, source));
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

    /**
     * Tells whether work goes to its task's sources alone: the checkout is one Porelo made, which
     * is no repository anybody follows and gets nothing back, whatever task pushed.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param gate The gate that holds the work.
     * @return Whether it does.
     */
    static boolean made(final PoreloContext context, final String project, final GitGate gate) {
        final Project known = GateSupport.byName(context, project);
        return known.allRepositories().stream()
                .anyMatch(
                        each ->
                                each.made()
                                        && GateSupport.mirror(context, known, each)
                                                .equals(gate.mirror()));
    }

    /**
     * Tells whether a push goes to its task's sources alone: its start made the checkout from them.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param gate The gate that holds the work.
     * @param name The push.
     * @return Whether it does.
     */
    static boolean alone(
            final PoreloContext context,
            final String project,
            final GitGate gate,
            final String name) {
        return target(context, project, gate, name) == WorkTarget.Kind.SOURCES;
    }

    private static WorkTarget.@Nullable Kind target(
            final PoreloContext context,
            final String project,
            final GitGate gate,
            final String name) {
        final Project known = GateSupport.byName(context, project);
        final Repository repository =
                known.allRepositories().stream()
                        .filter(
                                each ->
                                        GateSupport.mirror(context, known, each)
                                                .equals(gate.mirror()))
                        .findFirst()
                        .orElse(null);
        final WorkTarget target =
                repository == null ? null : WorkTarget.ofWaiting(context, known, repository, name);
        return target == null ? null : target.kind();
    }

    /**
     * Tells whether a push's task was started with sources. Work that names no task of its own, as
     * an agent's rescue, was not.
     *
     * @param gate The gate that holds the work.
     * @param name The push.
     * @return Whether it was.
     */
    static boolean sourced(final GitGate gate, final String name) {
        return name.matches(Project.TASK_NAME_PATTERN)
                && !TaskSources.waiting(gate.mirror(), name).all().isEmpty();
    }

    /**
     * Names the changed files of a task in a made checkout that no repository gets.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param gate The gate that holds the work.
     * @param name The push.
     * @param commit The work.
     * @return The files; none for a checkout that has a repository of its own to go to.
     */
    static List<String> outside(
            final PoreloContext context,
            final String project,
            final GitGate gate,
            final String name,
            final String commit) {
        if (!alone(context, project, gate, name)) {
            return List.of();
        }
        final TaskSources sources =
                sourced(gate, name) ? TaskSources.waiting(gate.mirror(), name) : TaskSources.NONE;
        return SourceReleases.outside(context, gate.mirror(), sources, commit);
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
                SourceReleases.of(
                        context,
                        project.name(),
                        repository,
                        mirror,
                        limit,
                        (pushed, source) ->
                                SourceBuilds.follow(context, project.name(), pushed, source));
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
