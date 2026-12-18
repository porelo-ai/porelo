package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.gate.SourceInputs;
import org.jspecify.annotations.Nullable;

/** What a start says of the repositories its checkout is made of. */
final class SourceLines {

    private SourceLines() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Names each source the task works on.
     *
     * @param checks The checks, none refusing.
     * @return One line for each.
     */
    static List<String> ready(final List<SourceChecks.Check> checks) {
        return checks.stream()
                .map(
                        check ->
                                "source         "
                                        + SourceInputs.shown(check.directory())
                                        + " from "
                                        + SourceInputs.shown(String.valueOf(check.address())))
                .toList();
    }

    /**
     * Names each source that could not be asked whether it takes the person's push.
     *
     * @param checks The checks, none refusing.
     * @return One warning for each.
     */
    static List<String> unchecked(final List<SourceChecks.Check> checks) {
        return checks.stream()
                .filter(check -> !Boolean.TRUE.equals(check.pushChecked()))
                .map(
                        check ->
                                "'"
                                        + SourceInputs.shown(check.directory())
                                        + "': right to push not checked - "
                                        + check.detail())
                .toList();
    }

    /**
     * Says where each of a task's sources stands, and how a person releases what is still open.
     *
     * @param context The machine.
     * @param task The task.
     * @return One line for each source, and one with the command while a release is open.
     */
    static List<String> status(final PoreloContext context, final TaskInventory.Task task) {
        final String project = task.project();
        final String name = String.valueOf(task.asMap().getOrDefault("task", ""));
        if (project == null || name.isEmpty() || task.sources().all().isEmpty()) {
            return List.of();
        }
        final Path mirror = GateSupport.mirror(context, project, task.repository());
        return status(
                project,
                task.repository(),
                name,
                task.sources(),
                SourceReleases.kept(mirror, name, task.sources()),
                SourceReleases.open(mirror, name, task.sources()));
    }

    /**
     * Says what the newest build at each of a task's sources did, and what keeps one from being
     * read.
     *
     * @param context The machine.
     * @param task The task.
     * @return One line for each source whose builds are followed or should be.
     */
    static List<String> builds(final PoreloContext context, final TaskInventory.Task task) {
        final TaskBuilds builds = new TaskBuilds(context.paths().tasks());
        final List<String> lines = new ArrayList<>();
        for (final TaskSources.Source source : task.sources().all()) {
            final TaskBuilds.SourceView view = builds.source(task.name(), source.directory());
            final String shown = SourceInputs.shown(source.directory());
            if (!view.problem().isEmpty()) {
                lines.add(shown + "  " + view.problem());
            }
            if (!view.builds().isEmpty()) {
                final TaskBuilds.Seen seen = view.builds().getFirst();
                lines.add(
                        shown
                                + " "
                                + seen.commit().substring(0, Math.min(12, seen.commit().length()))
                                + "  "
                                + seen.verdict()
                                + " since "
                                + seen.since()
                                + (seen.detail().isEmpty() ? "" : " - " + seen.detail()));
            }
        }
        return lines;
    }

    /** As {@link #status(PoreloContext, TaskInventory.Task)}, of what was read. */
    static List<String> status(
            final String project,
            final @Nullable String repository,
            final String name,
            final TaskSources sources,
            final Map<String, SourceReleases.Push> pushes,
            final String open) {
        final List<String> lines = new ArrayList<>();
        for (final TaskSources.Source source : sources.all()) {
            final SourceReleases.Push push = pushes.get(source.directory());
            lines.add(
                    SourceInputs.shown(source.directory())
                            + " to "
                            + SourceInputs.shown(source.address())
                            + "  "
                            + (push == null
                                    ? "nothing released yet"
                                    : push.state().name().toLowerCase(Locale.ROOT)
                                            + (push.commit().isEmpty()
                                                    ? ""
                                                    : " to "
                                                            + push.branch()
                                                            + " at "
                                                            + push.commit().substring(0, 12)
                                                            + ", "
                                                            + push.at())
                                            + (push.detail().isEmpty()
                                                    ? ""
                                                    : " - " + push.detail())));
        }
        if (!open.isEmpty()) {
            lines.add(
                    open.substring(0, 12)
                            + " has not reached every source; its next push or start sends it, or you:"
                            + " porelo gate approve --project "
                            + project
                            + (repository == null ? "" : " --repository " + repository)
                            + " --commit "
                            + open
                            + " -- "
                            + name);
        }
        return lines;
    }

    /**
     * Says why a start is refused.
     *
     * @param checks The checks, at least one refusing.
     * @return One line for each that refuses.
     */
    static String[] refused(final List<SourceChecks.Check> checks) {
        return checks.stream()
                .filter(check -> check.outcome() != SourceChecks.Outcome.READY)
                .map(
                        check ->
                                "'"
                                        + SourceInputs.shown(check.directory())
                                        + "'"
                                        + (check.address() == null
                                                ? ""
                                                : " from " + SourceInputs.shown(check.address()))
                                        + ": "
                                        + check.detail())
                .toArray(String[]::new);
    }
}
